package dev.tvchile.app.tv

import android.content.Context
import android.content.res.Configuration

// La interfaz de TV está diseñada en "dp de TV": un alto fijo de 540 dp (como Android TV 1080p y como la web de
// Nuvio, que mide 960×540). En una pantalla más chica (un celular apaisado) esas medidas no caben. Para que se vea
// IGUAL que en la TV pero entrando en la pantalla, se ajusta la densidad de la activity para que el alto siempre
// valga 540 dp: así todo el layout se escala solo para caber (pedido del usuario, 'como xuper', 05-11).
//
// Se aplica solo a las pantallas de la interfaz de TV (attachBaseContext con createConfigurationContext, por lo que
// no afecta a la interfaz del celular).
private const val DESIGN_HEIGHT_DP = 540f

fun tvScaledContext(base: Context): Context {
    val dm = base.resources.displayMetrics
    // El alto en apaisado es el lado más corto (sirve aunque la activity aún no haya girado)
    val landscapeHeightPx = minOf(dm.widthPixels, dm.heightPixels).coerceAtLeast(1)
    val targetDensity = landscapeHeightPx / DESIGN_HEIGHT_DP
    val config = Configuration(base.resources.configuration)
    config.densityDpi = (targetDensity * 160f).toInt().coerceAtLeast(60)
    return base.createConfigurationContext(config)
}
