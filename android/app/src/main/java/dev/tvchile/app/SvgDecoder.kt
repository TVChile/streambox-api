package dev.tvchile.app

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import com.bumptech.glide.load.Options
import com.bumptech.glide.load.ResourceDecoder
import com.bumptech.glide.load.engine.Resource
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPool
import com.bumptech.glide.load.resource.bitmap.BitmapDrawableDecoder
import com.bumptech.glide.load.resource.bitmap.BitmapResource
import com.bumptech.glide.request.target.Target
import com.caverock.androidsvg.SVG
import java.io.InputStream

/**
 * Imágenes en SVG (07-12, el usuario con foto de Breaking Bad: «¿por qué no carga el logo?» y «la app debe igual saber
 * svg»). TMDB guarda algunos logos solo como SVG y Glide no sabe dibujarlos: salía el nombre escrito. Este lector
 * reconoce un SVG por sus primeros bytes y lo dibuja (AndroidSVG) al tamaño pedido, como cualquier otra imagen (con
 * transparencia). Lo demás (JPEG, PNG, WebP) sigue igual. 0 peticiones.
 */
class SvgDecoder(private val pool: BitmapPool) : ResourceDecoder<InputStream, Bitmap> {
    override fun handles(source: InputStream, options: Options): Boolean {
        if (!source.markSupported()) return false
        source.mark(512)
        val head = ByteArray(512)
        var n = 0
        try {
            while (n < head.size) { val r = source.read(head, n, head.size - n); if (r < 0) break; n += r }
        } finally { source.reset() }
        return isSvg(head, n)
    }

    override fun decode(source: InputStream, width: Int, height: Int, options: Options): Resource<Bitmap>? {
        val svg = SVG.getFromInputStream(source)
        val vw = svg.documentViewBox?.width() ?: svg.documentWidth
        val vh = svg.documentViewBox?.height() ?: svg.documentHeight
        if (vw <= 0f || vh <= 0f) return null
        if (svg.documentViewBox == null) svg.setDocumentViewBox(0f, 0f, vw, vh)
        // Al tamaño pedido (sin pasar de 1280 de ancho), con la forma del dibujo
        var w = if (width == Target.SIZE_ORIGINAL || width <= 0) vw.coerceAtLeast(600f) else width.toFloat()
        w = w.coerceAtMost(1280f)
        var h = w * vh / vw
        if (height != Target.SIZE_ORIGINAL && height > 0 && h > height && width != Target.SIZE_ORIGINAL) { h = height.toFloat(); w = h * vw / vh }
        val bw = w.toInt().coerceAtLeast(1); val bh = h.toInt().coerceAtLeast(1)
        svg.setDocumentWidth("100%"); svg.setDocumentHeight("100%")
        val b = pool.get(bw, bh, Bitmap.Config.ARGB_8888)
        b.eraseColor(0)
        svg.renderToCanvas(Canvas(b), android.graphics.RectF(0f, 0f, bw.toFloat(), bh.toFloat()))
        return BitmapResource.obtain(b, pool)
    }

    companion object {
        fun isSvg(b: ByteArray, n: Int): Boolean {
            val s = String(b, 0, n.coerceAtLeast(0), Charsets.ISO_8859_1).trimStart('﻿', ' ', '\n', '\r', '\t').lowercase()
            return s.startsWith("<svg") || (s.startsWith("<?xml") || s.startsWith("<!--") || s.startsWith("<!doctype svg")) && s.contains("<svg")
        }

        /** Lo llama OkGlide.install: antes que los lectores de siempre (solo toma los SVG). */
        fun install(glide: com.bumptech.glide.Glide, res: Resources) {
            val d = SvgDecoder(glide.bitmapPool)
            glide.registry.prepend(InputStream::class.java, Bitmap::class.java, d)
            glide.registry.prepend(InputStream::class.java, android.graphics.drawable.BitmapDrawable::class.java, BitmapDrawableDecoder(res, d))
        }
    }
}
