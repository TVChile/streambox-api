package dev.tvchile.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipFile

// 03-12: la actualización va con el perfil de arranque (app.dm) para que Android compile la app al instalarla.
// Se arma con la APK publicada de verdad (si está en el repositorio): el .dm trae «primary.prof» con la cabecera de
// perfil de ART («pro\0») y la versión que lee cada Android (010 en Android 9–11, como el M96Plus; 015 en 12–14).
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PerfilInstalacionTest {
    private fun apk(): File {
        val f = listOf("../public/app/apk/app.apk", "../../public/app/apk/app.apk").map(::File).firstOrNull { it.exists() }
        assumeTrue("sin APK publicada", f != null)
        val dir = Files.createTempDirectory("upd").toFile()
        return File(dir, "app.apk").also { f!!.copyTo(it) }
    }

    private fun prof(sdk: Int): ByteArray {
        val dm = Updater.dexMetadata(apk(), sdk)
        assertNotNull("no armó el .dm", dm)
        ZipFile(dm!!).use { z ->
            val e = z.getEntry("primary.prof"); assertNotNull(e)
            assertEquals(java.util.zip.ZipEntry.STORED, e.method)
            val b = z.getInputStream(e).readBytes()
            assertTrue("vacío", b.size > 100)
            assertEquals("pro", String(b, 0, 3))
            return b
        }
    }

    @Test fun android10() = assertEquals("010", String(prof(29), 4, 3))
    @Test fun android13() = assertEquals("015", String(prof(33), 4, 3))
    @Test fun android8SinPerfil() = assertNull(Updater.dexMetadata(apk(), 27))
    @Test fun android15() = assertEquals("015", String(prof(35), 4, 3)) // 1.9.340: librería 1.4.1
    @Test fun android16() = assertEquals("015", String(prof(36), 4, 3))
    @Test fun ofrecerSoloSiFaltaCompilar() {
        assertTrue(Updater.shouldOptimize(29, 2, asked = 0, now = 379))
        assertTrue(Updater.shouldOptimize(35, 0, asked = 0, now = 379))
        assertFalse(Updater.shouldOptimize(29, 1, asked = 0, now = 379)) // ya compilada
        assertFalse(Updater.shouldOptimize(29, 3, asked = 0, now = 379))
        assertFalse(Updater.shouldOptimize(29, 2, asked = 379, now = 379)) // ya se ofreció en esta versión
        assertFalse(Updater.shouldOptimize(27, 2, asked = 0, now = 379)) // Android 8: sin .dm
        assertFalse(Updater.shouldOptimize(29, 1 shl 16, asked = 0, now = 379)) // no se pudo saber
    }
}
