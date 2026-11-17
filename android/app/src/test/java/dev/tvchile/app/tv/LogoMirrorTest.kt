package dev.tvchile.app.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

// La huella de la copia del logo debe ser la misma que calcula la guía en GitHub (epg/mirror.js, hashOf)
class LogoMirrorTest {
    @Test fun mismaHuellaQueLaGuia() {
        assertEquals("90c33ea7d9757906", LogoMirror.hash("https://i.imgur.com/abc.png"))
        assertEquals("https://tvchile.pages.dev/epg/logo/90c33ea7d9757906.webp", LogoMirror.of("https://i.imgur.com/abc.png"))
    }

    @Test fun losSubidosNoCambian() {
        assertNull(LogoMirror.of("https://streambox-api.multi-source-api.workers.dev/v1/live/logo/3?v=1&key=x"))
        assertNull(LogoMirror.of("data:image/png;base64,xx"))
    }

    @Test fun siFallaUsaLaOriginal() {
        LogoMirror.failed("https://i.imgur.com/otro.png")
        assertNull(LogoMirror.of("https://i.imgur.com/otro.png"))
    }
}
