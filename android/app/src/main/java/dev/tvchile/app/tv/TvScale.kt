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
// 1.9.76 (pedido del usuario, 06-11, con fotos de la TV y del celular): en una TV 16:9 el ancho quedaba en 960 dp y
// en el celular en modo TV (20:9) en ~1200 dp, así que en la TV todo se veía "con zoom" (menos categorías, nombres
// partidos en dos líneas, como "DW En Español"). Ahora además se asegura un ANCHO mínimo de 1200 dp: en la TV 16:9
// todo se achica ~20 % y queda igual que en el celular; en el celular no cambia nada. El usuario aceptó que la letra
// quede ~20 % más chica en la TV a cambio de verse igual que en el celular.
private const val DESIGN_WIDTH_DP = 1200f

fun tvScaledContext(base: Context): Context {
    val dm = base.resources.displayMetrics
    // En apaisado el alto es el lado más corto y el ancho el más largo (sirve aunque la activity aún no haya girado)
    val landscapeHeightPx = minOf(dm.widthPixels, dm.heightPixels).coerceAtLeast(1)
    val landscapeWidthPx = maxOf(dm.widthPixels, dm.heightPixels).coerceAtLeast(1)
    // La menor de las dos: así caben siempre 540 dp de alto Y 1200 dp de ancho
    val targetDensity = minOf(landscapeHeightPx / DESIGN_HEIGHT_DP, landscapeWidthPx / DESIGN_WIDTH_DP)
    val config = Configuration(base.resources.configuration)
    config.densityDpi = (targetDensity * 160f).toInt().coerceAtLeast(60)
    dev.tvchile.app.TextSize.apply(base, config) // 1.9.231: tamaño de letra elegido en Configuración
    return base.createConfigurationContext(config)
}
