package dev.tvchile.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/** 31-12: en la ventana flotante solo va el video, aunque los episodios o el selector de temporada estén abiertos;
 *  y la flecha del selector va pegada a «Temporada 1». */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w891dp-h411dp-land-xxhdpi")
class VentanitaTest {
    private val k = PlayerActivity::class.java
    private fun campo(n: String) = k.getDeclaredField(n).apply { isAccessible = true }
    private fun listo() { repeat(5) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100)) } }

    private fun abrir(): Activity {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("tv", Context.MODE_PRIVATE).edit().putString("uiMode", "phone").commit()
        val eps = JSONArray()
        for (s in 1..2) for (e in 1..3) eps.put(JSONArray().put(s).put(e).put("Capítulo $e").put("Resumen").put(""))
        val req = JSONObject().put("directUrl", "http://127.0.0.1:9/v.m3u8").put("title", "Serie · T1:E1")
            .put("show", "Serie").put("season", 1).put("episode", 1).put("path", "series/tt0000001:1:1").put("episodes", eps)
        val a = Robolectric.buildActivity(k, Intent(ctx, k).putExtra(PlayerActivity.EXTRA_REQUEST, req.toString())).setup().get()
        campo("loaded").setBoolean(a, true)
        a.findViewById<View>(R.id.epsButton).performClick(); listo()
        assertEquals(View.VISIBLE, a.findViewById<View>(R.id.epsPanel).visibility)
        return a
    }
    private fun temporada(a: Activity): TextView {
        val r = ArrayList<View>(); a.findViewById<View>(R.id.epsPanel).findViewsWithText(r, "Temporada 1", View.FIND_VIEWS_WITH_TEXT)
        return r.first() as TextView
    }

    @Test fun conLosEpisodiosAbiertosSoloQuedaElVideo() {
        val a = abrir()
        temporada(a).performClick(); listo()
        val dlg = ShadowDialog.getLatestDialog(); assertNotNull(dlg); assertTrue(dlg.isShowing)
        a.onPictureInPictureModeChanged(true, Configuration(a.resources.configuration)); listo()
        assertEquals(false, dlg.isShowing)
        for (id in intArrayOf(R.id.epsPanel, R.id.controls, R.id.panel)) assertEquals(a.resources.getResourceEntryName(id), View.GONE, a.findViewById<View>(id).visibility)
        // Al volver a pantalla completa, el panel sigue cerrado y se puede abrir otra vez
        a.onPictureInPictureModeChanged(false, Configuration(a.resources.configuration)); listo()
        assertEquals(View.GONE, a.findViewById<View>(R.id.epsPanel).visibility)
        a.findViewById<View>(R.id.epsButton).performClick(); listo()
        assertEquals(View.VISIBLE, a.findViewById<View>(R.id.epsPanel).visibility)
    }

    @Test fun laFlechaVaPegadaAlTexto() {
        val a = abrir(); val t = temporada(a)
        val w = (t.parent as ViewGroup).width
        assertNotNull(t.compoundDrawablesRelative[2])
        assertTrue("texto ${t.width} de $w", t.width > 0 && t.width < w / 2)
    }
}
