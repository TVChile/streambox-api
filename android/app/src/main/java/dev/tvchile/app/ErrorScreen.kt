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
        if (!PlayerOptions.tvUi(a)) return showPhone(a, root, kind, backdrop, logo, retry, back)
        if (tvLook.isNotEmpty()) return showTvDemo(a, root, kind, backdrop, logo, retry, back)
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


    /** Diseño de TV (30-12, el usuario con foto de Dune: «haz mejor ese»; de 4 demos eligió la «B»: todo centrado sobre
     *  la imagen del título desenfocada y oscura, logo por superficie, botones redondeados). Vacío = el de antes. */
    internal var tvLook = "B"

    private fun showTvDemo(a: Activity, root: ViewGroup, kind: Kind, backdrop: Bitmap?, logo: Bitmap?,
                           retry: () -> Unit, back: () -> Unit): View {
        val m = a.resources.displayMetrics
        fun dp(v: Int) = (v * m.density).toInt()
        val look = tvLook
        val center = look == "B" || look == "D"
        val frame = FrameLayout(a).apply { setBackgroundColor(Color.BLACK); isClickable = true; tag = "errorScreen" }
        if (backdrop != null && look != "D") {
            // B: desenfocado (achicado y estirado: casi gratis); A y C: la imagen viva, oscura solo donde va el texto
            val img = if (look == "B") Bitmap.createScaledBitmap(Bitmap.createScaledBitmap(Bitmap.createScaledBitmap(backdrop, 64, 36, true), 24, 14, true), 320, 180, true) else backdrop
            frame.addView(ImageView(a).apply {
                setImageBitmap(img); scaleType = ImageView.ScaleType.CENTER_CROP
                setColorFilter(Color.argb(when (look) { "B" -> 150; "C" -> 70; else -> 60 }, 0, 0, 0))
            }, FrameLayout.LayoutParams(-1, -1))
            if (look == "A") {
                frame.addView(View(a).apply { background = dev.tvchile.app.tv.SoftScrim.create(k = 1.9, top = 0.92, edge = 0.0) },
                    FrameLayout.LayoutParams((m.widthPixels * 0.85f).toInt(), -1))
                frame.addView(View(a).apply { background = dev.tvchile.app.tv.SoftScrim.soft(1.4, up = true) },
                    FrameLayout.LayoutParams(-1, (m.heightPixels * 0.45f).toInt(), Gravity.BOTTOM))
            }
            if (look == "B") frame.addView(View(a).apply {
                background = GradientDrawable().apply { gradientType = GradientDrawable.RADIAL_GRADIENT; gradientRadius = m.widthPixels * 0.75f
                    colors = intArrayOf(Color.argb(60, 0, 0, 0), Color.argb(200, 0, 0, 0)) }
            }, FrameLayout.LayoutParams(-1, -1))
        }
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; gravity = if (center) Gravity.CENTER_HORIZONTAL else Gravity.START }
        val card = if (look == "C") col.apply {
            setPadding(dp(36), dp(34), dp(36), dp(32))
            background = GradientDrawable().apply { setColor(Color.argb(238, 14, 16, 20)); cornerRadius = dp(22).toFloat(); setStroke(dp(1), Color.argb(40, 255, 255, 255)) }
        } else col
        // Logo por superficie (uno cuadrado no se ve gigante ni uno ancho diminuto)
        if (logo != null && look != "D") {
            val ratio = logo.width.toFloat() / logo.height.coerceAtLeast(1)
            var h = Math.sqrt((if (look == "C") 16000.0 else 26000.0) / ratio).toFloat()
            var w = h * ratio
            val maxW = if (look == "C") 300f else 400f; val maxH = if (look == "C") 90f else 120f
            if (w > maxW) { w = maxW; h = w / ratio }; if (h > maxH) { h = maxH; w = h * ratio }
            col.addView(ImageView(a).apply { setImageBitmap(logo); scaleType = ImageView.ScaleType.FIT_CENTER },
                LinearLayout.LayoutParams(dp(w.toInt()), dp(h.toInt())).apply { bottomMargin = dp(if (look == "C") 22 else 34) })
        }
        if (look == "C" || look == "D") col.addView(TextView(a).apply {
            text = "!"; gravity = Gravity.CENTER; setTextColor(Color.parseColor("#FFC14D")); textSize = 22f; setTypeface(typeface, Typeface.BOLD)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.argb(40, 255, 193, 77)); setStroke(dp(2), Color.parseColor("#FFC14D")) }
        }, LinearLayout.LayoutParams(dp(46), dp(46)).apply { bottomMargin = dp(18) })
        if (look == "A") col.addView(TextView(a).apply {
            text = "ERROR DE REPRODUCCIÓN"; setTextColor(Color.parseColor("#FFC14D")); textSize = 14f; letterSpacing = 0.14f; setTypeface(typeface, Typeface.BOLD)
        }, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = dp(10) })
        col.addView(TextView(a).apply {
            text = kind.title; setTextColor(Color.WHITE); textSize = if (look == "C") 27f else 31f; setTypeface(typeface, Typeface.BOLD)
            gravity = if (center) Gravity.CENTER else Gravity.START; letterSpacing = -0.01f; setShadowLayer(dp(8).toFloat(), 0f, dp(1).toFloat(), Color.argb(120, 0, 0, 0))
        }, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = dp(12) })
        col.addView(TextView(a).apply {
            text = kind.text; setTextColor(Color.parseColor("#D6D6DA")); textSize = if (look == "C") 17f else 18f; setLineSpacing(dp(3).toFloat(), 1f)
            gravity = if (center) Gravity.CENTER else Gravity.START; setShadowLayer(dp(6).toFloat(), 0f, 0f, Color.argb(110, 0, 0, 0))
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(30) })
        fun button(label: String, icon: Int, action: () -> Unit) = TextView(a).apply {
            text = label; textSize = 18f; setTypeface(typeface, Typeface.BOLD); gravity = Gravity.CENTER
            isFocusable = true; isClickable = true; minHeight = dp(52); setPadding(dp(26), 0, dp(30), 0)
            compoundDrawablePadding = dp(10)
            val d = if (look == "D") null else a.getDrawable(icon)?.mutate()
            d?.setBounds(0, 0, dp(20), dp(20)); setCompoundDrawables(d, null, null, null)
            val rad = if (look == "D") 8 else 26
            background = StateListDrawable().apply {
                fun r(c: Int, s: Int = 0) = GradientDrawable().apply { setColor(c); cornerRadius = dp(rad).toFloat(); if (s != 0) setStroke(dp(1), s) }
                addState(intArrayOf(android.R.attr.state_focused), r(Color.WHITE))
                addState(intArrayOf(android.R.attr.state_pressed), r(Color.WHITE))
                addState(intArrayOf(), r(Color.argb(if (look == "D") 34 else 60, 255, 255, 255), Color.argb(50, 255, 255, 255)))
            }
            fun paint(f: Boolean) { val c = if (f) Color.BLACK else Color.WHITE; setTextColor(c); d?.setTint(c) }
            paint(false); setOnFocusChangeListener { _, f -> paint(f) }; setOnClickListener { action() }
        }
        val retryB = button("Reintentar", R.drawable.ic_err_retry, retry)
        val backB = button("Volver", R.drawable.ic_err_back, back)
        if (look == "D") {
            col.addView(retryB, LinearLayout.LayoutParams(dp(320), -2).apply { bottomMargin = dp(12) })
            col.addView(backB, LinearLayout.LayoutParams(dp(320), -2))
        } else {
            val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = if (center) Gravity.CENTER_HORIZONTAL else Gravity.START }
            row.addView(retryB, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(14) }); row.addView(backB)
            col.addView(row, LinearLayout.LayoutParams(-1, -2))
        }
        col.addView(TextView(a).apply {
            text = "Código de error: ${kind.code}"; setTextColor(Color.parseColor("#A8A8AE")); textSize = 14f
            gravity = if (center) Gravity.CENTER else Gravity.START
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(24) })
        val colW = when (look) { "C" -> minOf(dp(540), m.widthPixels - dp(64)); "D" -> minOf(dp(560), m.widthPixels - dp(64)); else -> minOf(dp(600), m.widthPixels - dp(64)) }
        val screenH = root.height.takeIf { it > 0 } ?: m.heightPixels
        card.measure(View.MeasureSpec.makeMeasureSpec(colW, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val natural = card.measuredHeight
        val room = (screenH * if (look == "C") 0.82f else 0.72f).toInt()
        val fit = natural > room && room > 0
        frame.addView(card, FrameLayout.LayoutParams(colW, if (fit) natural else -2).apply {
            gravity = if (center) Gravity.CENTER else (Gravity.CENTER_VERTICAL or Gravity.START)
            if (!center) marginStart = dp(if (m.widthPixels > dp(700)) 80 else 28)
        })
        if (fit) { val sc = room.toFloat() / natural; card.pivotX = if (center) colW / 2f else 0f; card.pivotY = natural / 2f; card.scaleX = sc; card.scaleY = sc }
        root.addView(frame, ViewGroup.LayoutParams(-1, -1))
        frame.alpha = 0f; frame.animate().alpha(1f).setDuration(250).withLayer().start()
        retryB.requestFocus()
        return frame
    }

    /** Diseño del celular (demos del 30-12; el elegido queda de fábrica). */
    internal var phoneLook = "N"

    // 30-12 (el usuario con foto: «en TV está bien el diseño pero en celular se ve como muy de TV»): diseño propio del
    // celular, más chico y con botones de celular. Demos: A centrado, B a la izquierda compacto, C tarjeta, D ícono;
    // el usuario eligió «tipo Netflix» (N): fondo negro, todo centrado, sin imagen ni logo, el código bajo el texto y
    // los botones rectangulares lado a lado («Reintentar» blanco, «Volver» gris)
    private fun showPhone(a: Activity, root: ViewGroup, kind: Kind, backdrop: Bitmap?, logo: Bitmap?,
                          retry: () -> Unit, back: () -> Unit): View {
        fun dp(v: Int) = (v * a.resources.displayMetrics.density).toInt()
        val look = phoneLook
        val center = look != "B"
        val frame = FrameLayout(a).apply { setBackgroundColor(Color.BLACK); isClickable = true; tag = "errorScreen" }
        if (backdrop != null && look != "D" && look != "N") frame.addView(ImageView(a).apply {
            setImageBitmap(backdrop); scaleType = ImageView.ScaleType.CENTER_CROP
            setColorFilter(Color.argb(if (look == "B") 140 else 205, 0, 0, 0))
        }, FrameLayout.LayoutParams(-1, -1))
        if (look == "B") frame.addView(View(a).apply {
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.argb(235, 0, 0, 0), Color.argb(160, 0, 0, 0), Color.argb(30, 0, 0, 0)))
        }, FrameLayout.LayoutParams(-1, -1))
        val col = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; gravity = if (center) Gravity.CENTER_HORIZONTAL else Gravity.START
            if (look == "C") {
                background = GradientDrawable().apply { setColor(Color.parseColor("#F215181C")); cornerRadius = dp(18).toFloat() }
                setPadding(dp(24), dp(22), dp(24), dp(20))
            }
        }
        val tg = if (center) Gravity.CENTER else Gravity.START
        if (look == "D") col.addView(TextView(a).apply {
            text = "!"; setTextColor(Color.WHITE); textSize = 26f; setTypeface(typeface, Typeface.BOLD); gravity = Gravity.CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setStroke(dp(2), Color.WHITE) }
        }, LinearLayout.LayoutParams(dp(52), dp(52)).apply { bottomMargin = dp(16); gravity = Gravity.CENTER_HORIZONTAL })
        else if (logo != null && look != "N") col.addView(ImageView(a).apply {
            setImageBitmap(logo); adjustViewBounds = true; alpha = 0.9f
            scaleType = if (center) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.FIT_START
        }, LinearLayout.LayoutParams(-2, dp(if (look == "C") 38 else 44)).apply { bottomMargin = dp(16); gravity = if (center) Gravity.CENTER_HORIZONTAL else Gravity.START })
        col.addView(TextView(a).apply {
            text = kind.title; setTextColor(Color.WHITE); textSize = 19f; setTypeface(typeface, Typeface.BOLD); gravity = tg
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        col.addView(TextView(a).apply {
            text = kind.text; setTextColor(Color.parseColor("#C2C6D0")); textSize = 14f; gravity = tg; setLineSpacing(0f, 1.15f)
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(if (look == "N") 6 else 20) })
        if (look == "N") col.addView(TextView(a).apply {
            text = "Código de error: ${kind.code}"; setTextColor(Color.parseColor("#A8A8AE")); textSize = 12f; gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(22) })
        fun button(label: String, filled: Boolean, outline: Boolean, action: () -> Unit) = TextView(a).apply {
            text = label; textSize = 15f; setTypeface(typeface, Typeface.BOLD); gravity = Gravity.CENTER
            isClickable = true; isFocusable = true; minHeight = dp(44); minWidth = dp(120); setPadding(dp(20), 0, dp(20), 0)
            setTextColor(if (filled) Color.BLACK else Color.WHITE)
            background = StateListDrawable().apply {
                fun r(fill: Int, stroke: Int) = GradientDrawable().apply {
                    setColor(fill); cornerRadius = dp(if (look == "B") 8 else if (look == "N") 4 else 22).toFloat(); if (stroke != 0) setStroke(dp(1), stroke)
                }
                when {
                    look == "N" && !filled -> { addState(intArrayOf(android.R.attr.state_pressed), r(Color.parseColor("#4A4A4F"), 0)); addState(intArrayOf(), r(Color.parseColor("#333336"), 0)) }
                    filled -> { addState(intArrayOf(android.R.attr.state_pressed), r(Color.parseColor("#D9D9DE"), 0)); addState(intArrayOf(), r(Color.WHITE, 0)) }
                    outline -> { addState(intArrayOf(android.R.attr.state_pressed), r(Color.argb(60, 255, 255, 255), Color.argb(150, 255, 255, 255))); addState(intArrayOf(), r(Color.TRANSPARENT, Color.argb(150, 255, 255, 255))) }
                    else -> { addState(intArrayOf(android.R.attr.state_pressed), r(Color.argb(40, 255, 255, 255), 0)); addState(intArrayOf(), r(Color.TRANSPARENT, 0)) }
                }
            }
            setOnClickListener { action() }
        }
        if (look == "C") {
            // Tarjeta: los botones uno sobre otro, a todo el ancho
            col.addView(button("Reintentar", true, false, retry), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
            col.addView(button("Volver", false, false, back), LinearLayout.LayoutParams(-1, -2))
        } else if (look == "D") {
            col.addView(button("Reintentar", true, false, retry), LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(4) })
            col.addView(button("Volver", false, false, back), LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL })
        } else {
            val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = if (center) Gravity.CENTER else Gravity.START }
            if (look == "N") {
                row.addView(button("Reintentar", true, false, retry), LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(10) })
                row.addView(button("Volver", false, false, back))
            } else if (center) {
                row.addView(button("Volver", false, true, back), LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(12) })
                row.addView(button("Reintentar", true, false, retry))
            } else {
                row.addView(button("Reintentar", true, false, retry), LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(10) })
                row.addView(button("Volver", false, true, back))
            }
            col.addView(row, LinearLayout.LayoutParams(-1, -2))
        }
        if (look != "N") col.addView(TextView(a).apply {
            text = "Código de error: ${kind.code}"; setTextColor(Color.parseColor("#8A8F98")); textSize = 12f; gravity = tg
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
        val m = a.resources.displayMetrics
        val colW = when (look) { "B" -> minOf(dp(380), (m.widthPixels * 0.55f).toInt()); "C" -> minOf(dp(340), m.widthPixels - dp(48)); else -> minOf(dp(400), m.widthPixels - dp(48)) }
        val screenH = root.height.takeIf { it > 0 } ?: m.heightPixels
        col.measure(View.MeasureSpec.makeMeasureSpec(colW, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val natural = col.measuredHeight
        val room = screenH - dp(40)
        val fit = natural > room && room > 0
        frame.addView(col, FrameLayout.LayoutParams(colW, if (fit) natural else -2).apply {
            gravity = if (center) Gravity.CENTER else (Gravity.CENTER_VERTICAL or Gravity.START)
            if (!center) marginStart = dp(36)
        })
        if (fit) { val sc = room.toFloat() / natural; col.pivotX = if (center) colW / 2f else 0f; col.pivotY = natural / 2f; col.scaleX = sc; col.scaleY = sc }
        root.addView(frame, ViewGroup.LayoutParams(-1, -1))
        frame.alpha = 0f; frame.animate().alpha(1f).setDuration(250).withLayer().start()
        return frame
    }
}
