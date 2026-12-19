package dev.tvchile.app

import android.app.Application
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// 1.9.493 (19-12, pedido del usuario: «que todos se actualicen solos, sin molestar»): en Android 12+ una tarea de
// fondo cada 6 h (solo con wifi o cable, sigue tras reiniciar el equipo) baja e instala la versión nueva sin preguntar.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ActualizarSolaTest {
    @Test fun soloDesdeAndroid12() {
        assertFalse(Updater.silentSupported(30)) // Android 11: queda como antes (a mano)
        assertTrue(Updater.silentSupported(31))
        assertTrue(Updater.silentSupported(35))
    }

    @Test fun laTareaQuedaProgramadaCada6hConWifi() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Updater.scheduleSilent(app)
        val js = app.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
        val job = js.getPendingJob(7302)
        assertNotNull("no quedó programada", job)
        assertEquals(6 * 3600_000L, job!!.intervalMillis)
        assertEquals(JobInfo.NETWORK_TYPE_UNMETERED, job.networkType)
        assertTrue("debe seguir tras reiniciar", job.isPersisted)
        assertEquals(ComponentName(app, SilentUpdateJob::class.java), job.service)
        // otra vez: no se vuelve a programar (no se reinicia el reloj de las 6 h)
        Updater.scheduleSilent(app)
        assertEquals(1, js.allPendingJobs.count { it.id == 7302 })
    }

    @Test fun permisosYTareaEnElManifiesto() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        @Suppress("DEPRECATION")
        val perms = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty().toList()
        assertTrue(perms.contains("android.permission.UPDATE_PACKAGES_WITHOUT_USER_ACTION"))
        assertTrue(perms.contains("android.permission.RECEIVE_BOOT_COMPLETED"))
        val si = app.packageManager.getServiceInfo(ComponentName(app, SilentUpdateJob::class.java), 0)
        assertEquals("android.permission.BIND_JOB_SERVICE", si.permission)
    }
}
