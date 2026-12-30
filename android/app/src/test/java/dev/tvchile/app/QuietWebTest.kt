package dev.tvchile.app

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Toda ventana web escondida se calla antes de abrir la página (30-12). */
class QuietWebTest {
    @Test fun ningunaVentanaEscondidaSuena() {
        val made = Regex("""= WebView\(\w+\)""")
        val found = File("src/main/java").walk().filter { it.extension == "kt" && made.containsMatchIn(it.readText()) }.toList()
        assertTrue("no se encontraron ventanas", found.size >= 3)
        for (f in found) {
            val s = f.readText()
            for (m in made.findAll(s)) {
                val mute = s.indexOf("QuietWeb.mute(web)", m.range.first)
                val load = s.indexOf(".loadUrl(", m.range.first)
                assertTrue("${f.name}: la ventana puede sonar", mute in 0 until load)
            }
        }
    }
}
