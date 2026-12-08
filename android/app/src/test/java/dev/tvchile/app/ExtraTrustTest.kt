package dev.tvchile.app

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate

// 1.9.406: los canales de GTD fallaban en Android 13 y las TV box con «Trust anchor for certification path not found»:
// su certificado (*.gtd.cl, Sectigo) sale de la raíz nueva «Sectigo R46», que esos Android no traen, y a veces el
// servidor no manda el «puente» hacia la raíz vieja «AAA Certificate Services» (que sí traen). Aquí el «sistema» es un
// revisor que conoce solo AAA (como Android 13) y la hoja es la de verdad de tv-mgmt.gtd.cl.
// 1.9.408: lo mismo para cualquier servidor: las raíces de Mozilla que faltan, el eslabón que falta bajado de la
// dirección que trae el certificado (aquí, los archivos reales de crt.sectigo.com, sin internet) y la hora del equipo.
@RunWith(RobolectricTestRunner::class)
class ExtraTrustTest {
    @get:Rule val carpeta = TemporaryFolder()

    private fun bytes(name: String): ByteArray = javaClass.classLoader!!.getResourceAsStream("certs/$name")!!.use { it.readBytes() }
    private fun cert(name: String): X509Certificate =
        javaClass.classLoader!!.getResourceAsStream("certs/$name")!!.use { CertificateFactory.getInstance("X.509").generateCertificate(it) as X509Certificate }

    private val hoja = cert("gtd-hoja.pem")
    private val puente = cert("r46-por-aaa.pem")
    private val r36 = ExtraTrust.certs[1]
    private val android13 = ExtraTrust.extraManager(listOf(cert("aaa.pem")))
    /** Un «Android 13» recién abierto (Conscrypt todavía no vio ningún puente) */
    private fun android13Nuevo() = ExtraTrust.extraManager(listOf(cert("aaa.pem")))
    /** La app SIN las raíces de GTD: para que solo sirva bajar el eslabón */
    private val sinRaices = ExtraTrust.extraManager(listOf(cert("falso.pem")))

    private val crt = "http://crt.sectigo.com/SectigoPublicServerAuthenticationCADVR36.crt"
    private val p7c = "http://crt.sectigo.com/SectigoPublicServerAuthenticationRootR46.p7c"
    private val enInternet = mapOf(
        crt to bytes("aia/SectigoPublicServerAuthenticationCADVR36.crt"),
        p7c to bytes("aia/SectigoPublicServerAuthenticationRootR46.p7c"),
    )
    private val pedidos = ArrayList<String>()

    @Before fun antes() {
        ExtraTrust.forgetMemory()
        ExtraTrust.storeDir = carpeta.root
        ExtraTrust.fetcher = { u -> pedidos += u; enInternet[u] }
        ExtraTrust.serverTime = { null }
        ExtraTrust.now = System::currentTimeMillis
    }

    @After fun despues() {
        ExtraTrust.storeDir = null
        ExtraTrust.fetcher = { null }
        ExtraTrust.now = System::currentTimeMillis
        ExtraTrust.ctx = null
        ExtraTrust.forgetMemory()
    }

    private fun rechaza(tm: javax.net.ssl.X509TrustManager, chain: Array<X509Certificate>): Boolean =
        try { tm.checkServerTrusted(chain, "ECDHE_RSA"); false } catch (e: CertificateException) { true }

    private fun hojaVigente() = assumeTrue("la hoja de GTD de la prueba ya venció", hoja.notAfter.time > System.currentTimeMillis())

    @Test fun raicesDeSectigo() {
        assertEquals(2, ExtraTrust.certs.size)
        assertTrue(ExtraTrust.certs[0].subjectX500Principal.name.contains("Root R46"))
        assertEquals(ExtraTrust.certs[0].subjectX500Principal, ExtraTrust.certs[0].issuerX500Principal) // raíz
        assertTrue(r36.subjectX500Principal.name.contains("DV R36"))
        assertEquals(r36.subjectX500Principal, hoja.issuerX500Principal)
        assertNotNull(ExtraTrust.lastError, ExtraTrust.socketFactory())
    }

    @Test fun gtdSinPuenteSeAceptaConLaRaizNueva() {
        hojaVigente()
        // Sin el puente (lo que mandaba a veces GTD), el «Android 13» la rechaza: el error de los reportes…
        assertTrue(rechaza(android13, arrayOf(hoja, r36)))
        // Con el puente la acepta, y Android (Conscrypt) se lo guarda: desde ahí acepta también sin el puente. Por eso al
        // abrir la app fallaba hasta que un servidor de GTD mandaba el puente, y después andaba todo («salir y volver»)
        android13.checkServerTrusted(arrayOf(hoja, r36, puente), "ECDHE_RSA")
        assertTrue(rechaza(android13Nuevo(), arrayOf(hoja, r36)))
        // …y con las raíces de la app se acepta (también si el servidor manda solo la hoja), sin bajar nada
        val tm = ExtraTrust.wrap(android13Nuevo())
        val antes = ExtraTrust.rescued
        tm.checkServerTrusted(arrayOf(hoja, r36), "ECDHE_RSA")
        tm.checkServerTrusted(arrayOf(hoja), "ECDHE_RSA")
        assertEquals(antes + 2, ExtraTrust.rescued)
        assertTrue(ExtraTrust.note().contains("*.gtd.cl"))
        assertTrue(pedidos.isEmpty())
        // Lo que el sistema ya acepta no pasa por las raíces extra
        tm.checkServerTrusted(arrayOf(hoja, r36, puente), "ECDHE_RSA")
        assertEquals(antes + 2, ExtraTrust.rescued)
    }

    @Test fun unCertificadoFalsoSigueRechazado() {
        val tm = ExtraTrust.wrap(android13)
        assertTrue(rechaza(tm, arrayOf(cert("falso.pem"))))
        assertTrue(ExtraTrust.note().contains("rechazada"))
        // El intermedio solo, presentado como si fuera el sitio, tampoco sirve (no es un certificado de sitio)
        assertTrue(rechaza(tm, arrayOf(cert("falso.pem"), r36)))
        assertTrue(pedidos.isEmpty()) // sin dirección de quien lo firmó, no se baja nada
    }

    @Test fun direccionesDeQuienLoFirmo() {
        assertEquals(listOf(crt), ExtraTrust.aiaUrls(hoja))
        assertEquals(listOf(p7c), ExtraTrust.aiaUrls(r36))
        assertTrue(ExtraTrust.aiaUrls(cert("aaa.pem")).isEmpty())
        // El .p7c de Sectigo trae la R46 sola y sus 3 puentes (por AAA, USERTrust y COMODO)
        val p = ExtraTrust.readCerts(enInternet.getValue(p7c))
        assertEquals(4, p.size)
        assertTrue(p.any { it == puente })
        assertEquals(listOf(r36), ExtraTrust.readCerts(enInternet.getValue(crt)))
    }

    @Test fun completaLaCadenaSolaYLaRecuerda() {
        hojaVigente()
        // El servidor manda SOLO su certificado y la app no trae nada de Sectigo: se baja el intermedio y los puentes
        val tm = ExtraTrust.wrap(android13Nuevo(), sinRaices)
        assertTrue(rechaza(android13Nuevo(), arrayOf(hoja)))
        tm.checkServerTrusted(arrayOf(hoja), "ECDHE_RSA")
        assertEquals(listOf(crt, p7c), pedidos)
        assertTrue(ExtraTrust.lastRescued.orEmpty(), ExtraTrust.lastRescued.orEmpty().contains("eslabón bajado"))
        assertTrue(File(carpeta.root, "eslabones.pem").exists())
        // En la misma apertura, otra conexión: ni Android ni la app vuelven a bajar nada
        ExtraTrust.wrap(android13Nuevo(), sinRaices).checkServerTrusted(arrayOf(hoja), "ECDHE_RSA")
        assertEquals(2, pedidos.size)
        // Al volver a abrir la app (memoria vacía) sale del equipo, sin internet
        ExtraTrust.forgetMemory()
        ExtraTrust.fetcher = { fail("no debe bajar nada: ya está guardado"); null }
        ExtraTrust.wrap(android13Nuevo(), sinRaices).checkServerTrusted(arrayOf(hoja), "ECDHE_RSA")
        assertTrue(ExtraTrust.lastRescued.orEmpty().contains("eslabón guardado"))
    }

    @Test fun sinInternetNoInsiste() {
        hojaVigente()
        ExtraTrust.fetcher = { u -> pedidos += u; null }
        val tm = ExtraTrust.wrap(android13Nuevo(), sinRaices)
        assertTrue(rechaza(tm, arrayOf(hoja)))
        assertTrue(rechaza(tm, arrayOf(hoja)))
        assertEquals(listOf(crt), pedidos) // la dirección que falló espera 30 min
        assertTrue(ExtraTrust.note().contains("rechazada"))
        assertFalse(File(carpeta.root, "eslabones.pem").exists()) // nada que no haya servido
    }

    @Test fun raicesDeMozillaEnLaApp() {
        ExtraTrust.init(RuntimeEnvironment.getApplication())
        val r = ExtraTrust.bundled()
        assertTrue("${r.size} raíces", r.size >= 70)
        for (c in r) {
            assertEquals(c.subjectX500Principal, c.issuerX500Principal) // todas raíces
            c.verify(c.publicKey)
        }
        val nombres = r.map { it.subjectX500Principal.name }
        for (n in listOf("ISRG Root X1", "GTS Root R1", "Sectigo Public Server Authentication Root R46", "Amazon Root CA 1"))
            assertTrue(n, nombres.any { it.contains(n) })
        // Con ellas (sin las constantes de GTD de por medio) también se acepta GTD sin el puente
        hojaVigente()
        val tm = ExtraTrust.wrap(android13Nuevo(), ExtraTrust.extraManager(r + r36))
        tm.checkServerTrusted(arrayOf(hoja, r36), "ECDHE_RSA")
        ExtraTrust.wrap(android13Nuevo()).checkServerTrusted(arrayOf(hoja, r36), "ECDHE_RSA") // la de la app (con contexto)
        assertTrue(pedidos.isEmpty())
    }

    @Test fun horaDelEquipoCorrida() {
        hojaVigente()
        // La TV quedó 3 años adelantada: el certificado le parece vencido. No se baja nada (no sirve) y se pregunta la hora
        ExtraTrust.serverTime = { System.currentTimeMillis() }
        ExtraTrust.now = { System.currentTimeMillis() + 3L * 365 * 86_400_000 }
        assertTrue(rechaza(ExtraTrust.wrap(android13Nuevo(), sinRaices), arrayOf(hoja)))
        assertTrue(pedidos.isEmpty())
        assertTrue(ExtraTrust.clockWrong)
        assertTrue(ExtraTrust.note().contains("hora del equipo"))
        // Corregida la hora del equipo, deja de decirlo (sin volver a preguntar)
        ExtraTrust.now = System::currentTimeMillis
        assertFalse(ExtraTrust.clockWrong)
        // Una hora bien no se marca como mal
        ExtraTrust.forgetMemory()
        ExtraTrust.serverTime = { System.currentTimeMillis() + 60_000 }
        ExtraTrust.checkClock(arrayOf(cert("falso.pem")))
        assertFalse(ExtraTrust.clockWrong)
    }
}
