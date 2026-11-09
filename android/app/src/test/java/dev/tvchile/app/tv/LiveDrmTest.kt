package dev.tvchile.app.tv

import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// 09-11: la reserva y la vista previa de la guía valen sin DRM y con ClearKey con las claves en el canal (Chilevisión,
// Mega Tiempo, CHV Contigo); no con DRM que pide licencia a un servidor (Widevine/PlayReady/ClearKey por servidor).
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LiveDrmTest {
    @Test fun sinDrm() = assertTrue(LiveDrm.canPreload(null))
    @Test fun clearKeyConClaves() = assertTrue(LiveDrm.canPreload(JSONObject("""{"type":"clearkey","keys":[{"kid":"abc","k":"def"}]}""")))
    @Test fun clearKeyConServidor() = assertFalse(LiveDrm.canPreload(JSONObject("""{"type":"clearkey","license":"https://lic/x"}""")))
    @Test fun widevine() = assertFalse(LiveDrm.canPreload(JSONObject("""{"type":"widevine","license":"https://lic/wv"}""")))
    @Test fun playready() = assertFalse(LiveDrm.canPreload(JSONObject("""{"type":"playready","license":"https://lic/pr"}""")))
}
