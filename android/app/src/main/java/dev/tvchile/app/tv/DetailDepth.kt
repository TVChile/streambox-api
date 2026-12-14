package dev.tvchile.app.tv

/**
 * 14-12 (el usuario: «si abro varias fichas el parallax marea» → «que lo haga cada vez más suave»): fuerza del efecto
 * de profundidad al abrir una ficha. Cada ficha seguida tiene la mitad que la anterior (1, ½, ¼…); cada 30 s sin
 * abrir fichas se recupera un paso.
 */
object DetailDepth {
    private const val RECOVER_MS = 30_000L
    private var last = 0L
    private var steps = 0f

    /** Fuerza para una ficha que se abre ahora (1 = completo); anota esta apertura. */
    @Synchronized fun strength(now: Long): Float {
        if (last > 0) steps = maxOf(0f, steps - (now - last).toFloat() / RECOVER_MS)
        last = now
        val k = Math.pow(0.5, steps.toDouble()).toFloat()
        steps += 1f
        return k
    }

    @Synchronized fun reset() { last = 0L; steps = 0f }
}
