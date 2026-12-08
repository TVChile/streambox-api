package dev.tvchile.app

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

// Pantalla de error del reproductor (1.9.211, pedido del usuario 18-11: «como Netflix»; eligió la demo «Error A»):
// el fondo del título oscurecido, su logo, «No pudimos reproducir este título», una explicación corta y los botones
// Reintentar (enfocado, blanco) y Volver; abajo un código chico. NUNCA nombra ni insinúa fuentes ni servidores
// (pedido del usuario: «no debe nombrar siquiera fuente»). 1.9.279 (el usuario: «no añadas eso de NetMirror no tiene
// el título»): sin detalle técnico NUNCA, ni en modo prueba (va al registro de /v1/diag). Con el control y con el dedo. 0 peticiones (el fondo y el logo salen del caché de la ficha).
object ErrorScreen {
    enum class Kind(val title: String, val text: String, val code: String) {
        GENERIC("No pudimos reproducir este título", "Puede ser un problema momentáneo. Vuelve a intentarlo en un rato o elige otro título.", "R-01"),
        OFFLINE("Sin conexión a internet", "Revisa tu conexión y vuelve a intentarlo.", "R-02"),
        BUSY("No pudimos reproducir este título", "Hay mucha demanda en este momento. Vuelve a intentarlo en unos minutos.", "R-03"),
        // 1.9.408: la hora del equipo corrida (ExtraTrust): así ningún video abre
        CLOCK("La fecha y hora del equipo están mal", "Así no se puede abrir ningún video. Corrígela en la configuración del equipo (Fecha y hora) y vuelve a intentarlo.", "R-04"),
    }

    fun show(a: Activity, root: ViewGroup, kind: Kind, backdrop: Bitmap?, logo: Bitmap?,
             retry: () -> Unit, back: () -> Unit): View {
        fun dp(v: Int) = (v * a.resources.displayMetrics.density).toInt()
        val frame = FrameLayout(a).apply { setBackgroundColor(Color.BLACK); isClickable = true; tag = "errorScreen" }
        if (backdrop != null) frame.addView(ImageView(a).apply {
            setImageBitmap(backdrop); scaleType = ImageView.ScaleType.CENTER_CROP
            setColorFilter(Color.argb(170, 0, 0, 0)) // oscurecido
        }, FrameLayout.LayoutParams(-1, -1))
        // Más oscuro a la izquierda, donde va el texto
        frame.addView(View(a).apply {
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.argb(220, 0, 0, 0), Color.argb(130, 0, 0, 0), Color.argb(50, 0, 0, 0)))
        }, FrameLayout.LayoutParams(-1, -1))
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.START }
        if (logo != null) col.addView(ImageView(a).apply {
            setImageBitmap(logo); adjustViewBounds = true; scaleType = ImageView.ScaleType.FIT_START; alpha = 0.92f
        }, LinearLayout.LayoutParams(-2, dp(72)).apply { bottomMargin = dp(30) })
        col.addView(TextView(a).apply {
            text = kind.title; setTextColor(Color.WHITE); textSize = 32f; setTypeface(typeface, Typeface.BOLD)
        }, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = dp(12) })
        col.addView(TextView(a).apply {
            text = kind.text; setTextColor(Color.parseColor("#C8C8CC")); textSize = 19f; setLineSpacing(0f, 1.2f)
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(30) })
        val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        fun button(label: String, icon: Int, action: () -> Unit) = TextView(a).apply {
            text = label; textSize = 18f; setTypeface(typeface, Typeface.BOLD); gravity = Gravity.CENTER_VERTICAL
            isFocusable = true; isClickable = true; minHeight = dp(52); setPadding(dp(22), 0, dp(26), 0)
            compoundDrawablePadding = dp(10)
            val d = a.getDrawable(icon)?.mutate()
            d?.setBounds(0, 0, dp(20), dp(20)); setCompoundDrawables(d, null, null, null)
            background = StateListDrawable().apply {
                fun r(c: Int) = GradientDrawable().apply { setColor(c); cornerRadius = dp(10).toFloat() }
                addState(intArrayOf(android.R.attr.state_focused), r(Color.WHITE))
                addState(intArrayOf(android.R.attr.state_pressed), r(Color.WHITE))
                addState(intArrayOf(), r(Color.argb(46, 255, 255, 255)))
            }
            fun paint(f: Boolean) { val c = if (f) Color.BLACK else Color.WHITE; setTextColor(c); d?.setTint(c) }
            paint(false)
            setOnFocusChangeListener { _, f -> paint(f) }
            setOnClickListener { action() }
        }
        val retryB = button("Reintentar", R.drawable.ic_err_retry, retry)
        row.addView(retryB, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(14) })
        row.addView(button("Volver", R.drawable.ic_err_back, back))
        col.addView(row)
        col.addView(TextView(a).apply {
            text = "Código de error: ${kind.code}"
            setTextColor(Color.parseColor("#8A8F98")); textSize = 15f
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(26) })
        val colW = minOf(dp(620), a.resources.displayMetrics.widthPixels - dp(64))
        // 1.9.279 (el usuario con foto: «el diseño es más grande que la pantalla»: en el celular en modo TV y con la letra
        // agrandada, el logo quedaba cortado arriba y el texto abajo): se mide el bloque entero ANTES de mostrarlo; si no
        // cabe en el alto de la pantalla (con aire arriba y abajo), toma su alto real y se achica entero en la misma
        // proporción, desde su borde izquierdo y al centro en alto
        val screenH = root.height.takeIf { it > 0 } ?: a.resources.displayMetrics.heightPixels
        col.measure(View.MeasureSpec.makeMeasureSpec(colW, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val natural = col.measuredHeight
        // 1.9.341 (el usuario con foto de un celular acostado: «se ve muy grande en pantallas chicas»): el bloque ocupa
        // como mucho el 60 % del alto de la pantalla (en una TV ya mide eso: no cambia); en una pantalla baja se achica
        // entero en la misma proporción, letra, logo y botones juntos
        val room = (screenH * 0.6f).toInt()
        val fit = natural > room && room > 0
        frame.addView(col, FrameLayout.LayoutParams(colW, if (fit) natural else -2).apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.START; marginStart = dp(if (a.resources.displayMetrics.widthPixels > dp(700)) 72 else 28)
        })
        if (fit) { val sc = room.toFloat() / natural; col.pivotX = 0f; col.pivotY = natural / 2f; col.scaleX = sc; col.scaleY = sc }
        // 1.9.279 (el usuario con foto: «el diseño es más grande que la pantalla»: en el celular en modo TV y con la letra
        // agrandada, el logo quedaba cortado arriba y el texto abajo): si el bloque no cabe, se achica ENTERO en la misma
        // proporción (desde su borde izquierdo y al centro en alto) hasta que entre con aire arriba y abajo
        root.addView(frame, ViewGroup.LayoutParams(-1, -1))
        frame.alpha = 0f; frame.animate().alpha(1f).setDuration(250).withLayer().start()
        retryB.requestFocus()
        return frame
    }
}
