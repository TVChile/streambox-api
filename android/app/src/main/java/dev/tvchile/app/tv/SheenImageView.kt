package dev.tvchile.app.tv

import android.content.Context
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ComposeShader
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.util.AttributeSet
import android.widget.ImageView

// Logo de la pantalla de carga con una luz suave que lo cruza (1.9.155, demo «B + C» elegida por el usuario 15-11).
// `sheen` va de 0 a 1 (dónde está la luz; menos de 0 = sin luz). La luz solo cae sobre el logo. 0 peticiones.
//
// 1.9.273 (optimización extrema, mismo resultado en pantalla): antes, en CADA cuadro de la animación se abría una capa
// aparte (saveLayer: una imagen del tamaño del logo en la tarjeta gráfica), se dibujaba el logo dos veces y se creaba un
// degradado nuevo. Ahora la luz se dibuja en UNA pasada con un pincel que ya combina la franja con la forma del logo
// (ComposeShader: degradado × transparencia del logo), armado una vez por logo/tamaño; en cada cuadro solo se corre la
// franja (una matriz). Si el dibujo no es una imagen simple, se usa el método de antes.
class SheenImageView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : ImageView(ctx, attrs) {
    var sheen = -1f
        set(v) { if (field != v) { field = v; invalidate() } }
    /** Cuánta luz suma en el centro de la franja (0..1) */
    var sheenAmount = 0.35f

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val gradMatrix = Matrix()
    private val bmpMatrix = Matrix()
    private var gradient: LinearGradient? = null
    // Logo, tamaño, matriz y luz con que se armó el pincel (se compara sin crear objetos en cada cuadro)
    private var builtBmp: android.graphics.Bitmap? = null
    private var builtW = 0; private var builtH = 0; private var builtAmount = -1f
    private val builtVals = FloatArray(9); private val nowVals = FloatArray(9)
    private val builtBounds = android.graphics.Rect()
    // Método de antes (respaldo, p. ej. un dibujo que no es una imagen)
    private val legacy = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (sheen < 0f || drawable == null || width == 0) return
        val w = width.toFloat(); val h = height.toFloat()
        val half = w * 0.14f // ancho de la franja (como en la demo)
        val pos = -0.5f * w + sheen * 2f * w
        val bmp = (drawable as? BitmapDrawable)?.bitmap
        if (bmp == null || bmp.isRecycled) { legacyDraw(canvas, w, h, half, pos); return }
        imageMatrix.getValues(nowVals)
        if (bmp !== builtBmp || width != builtW || height != builtH || sheenAmount != builtAmount || drawable.bounds != builtBounds || !nowVals.contentEquals(builtVals)) {
            val a = (255 * sheenAmount).toInt().coerceIn(0, 255)
            // La franja en su propio lugar (centrada en 0): en cada cuadro solo se corre con la matriz
            val g = LinearGradient(-half, -h * 0.35f * 0.5f, half, h * 0.35f * 0.5f,
                intArrayOf(0x00FFFFFF, (a shl 24) or 0xFFFFFF, 0x00FFFFFF), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
            // El logo en el mismo lugar donde lo dibuja ImageView: píxeles → tamaño del dibujo → matriz de la vista → margen
            val b = drawable.bounds
            bmpMatrix.reset()
            bmpMatrix.setScale(b.width().toFloat() / bmp.width, b.height().toFloat() / bmp.height)
            bmpMatrix.postTranslate(b.left.toFloat(), b.top.toFloat())
            bmpMatrix.postConcat(imageMatrix)
            bmpMatrix.postTranslate(paddingLeft.toFloat(), paddingTop.toFloat())
            val logo = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { setLocalMatrix(bmpMatrix) }
            gradient = g
            // DST_IN: el color de la franja, solo donde el logo tiene forma (su transparencia)
            paint.shader = ComposeShader(g, logo, PorterDuff.Mode.DST_IN)
            builtBmp = bmp; builtW = width; builtH = height; builtAmount = sheenAmount
            builtBounds.set(drawable.bounds); nowVals.copyInto(builtVals)
        }
        gradMatrix.setTranslate(pos, 0f)
        gradient?.setLocalMatrix(gradMatrix)
        canvas.drawRect(0f, 0f, w, h, paint)
    }

    private fun legacyDraw(canvas: Canvas, w: Float, h: Float, half: Float, pos: Float) {
        val save = canvas.saveLayer(0f, 0f, w, h, null)
        super.onDraw(canvas)
        val a = (255 * sheenAmount).toInt().coerceIn(0, 255)
        legacy.shader = LinearGradient(pos - half, -h * 0.35f * 0.5f, pos + half, h * 0.35f * 0.5f,
            intArrayOf(0x00FFFFFF, (a shl 24) or 0xFFFFFF, 0x00FFFFFF), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, w, h, legacy)
        canvas.restoreToCount(save)
    }
}
