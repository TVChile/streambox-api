package dev.tvchile.app

import android.app.Activity
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import dev.tvchile.app.family.FamilyActivity
import dev.tvchile.app.family.FamilyTvActivity
import dev.tvchile.app.phone.PhoneDetailActivity
import dev.tvchile.app.phone.PhoneLiveActivity
import dev.tvchile.app.phone.PhoneSearchActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/** 27-12: en el celular el inicio, la ficha y la búsqueda no giran; En vivo y el reproductor sí. */
@RunWith(RobolectricTestRunner::class)
class CelularVerticalTest {
    private fun of(c: Class<out Activity>): Int {
        Shadows.shadowOf(RuntimeEnvironment.getApplication().packageManager).setSystemFeature(PackageManager.FEATURE_SENSOR_ACCELEROMETER, true)
        val a = Robolectric.buildActivity(c).get()
        Device.lockPortrait(a)
        return a.requestedOrientation
    }
    @Test @Config(qualifiers = "w400dp-h850dp") fun celular() {
        for (c in listOf(MainActivity::class.java, PhoneDetailActivity::class.java, PhoneSearchActivity::class.java, FamilyActivity::class.java))
            assertEquals(c.simpleName, ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, of(c))
        for (c in listOf(PhoneLiveActivity::class.java, PlayerActivity::class.java, FamilyTvActivity::class.java))
            assertNotEquals(c.simpleName, ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, of(c))
    }
    @Test @Config(qualifiers = "w1280dp-h800dp-land") fun tabletSigueGirando() {
        assertNotEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, of(MainActivity::class.java))
    }
}
