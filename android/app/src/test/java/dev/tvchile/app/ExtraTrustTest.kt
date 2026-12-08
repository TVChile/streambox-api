package dev.tvchile.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate

// 1.9.406: los canales de GTD fallaban en Android 13 y las TV box con «Trust anchor for certification path not found»:
// su certificado (*.gtd.cl, Sectigo) sale de la raíz nueva «Sectigo R46», que esos Android no traen, y a veces el
// servidor no manda el «puente» hacia la raíz vieja «AAA Certificate Services» (que sí traen). Aquí el «sistema» es un
// revisor que conoce solo AAA (como Android 13) y la hoja es la de verdad de tv-mgmt.gtd.cl.
@RunWith(RobolectricTestRunner::class)
class ExtraTrustTest {
    private fun cert(name: String): X509Certificate =
        javaClass.classLoader!!.getResourceAsStream("certs/$name")!!.use { CertificateFactory.getInstance("X.509").generateCertificate(it) as X509Certificate }

    private val hoja = cert("gtd-hoja.pem")
    private val puente = cert("r46-por-aaa.pem")
    private val r36 = ExtraTrust.certs[1]
    private val android13 = ExtraTrust.extraManager(listOf(cert("aaa.pem")))

    private fun rechaza(tm: javax.net.ssl.X509TrustManager, chain: Array<X509Certificate>): Boolean =
        try { tm.checkServerTrusted(chain, "ECDHE_RSA"); false } catch (e: CertificateException) { true }

    @Test fun raicesDeSectigo() {
        assertEquals(2, ExtraTrust.certs.size)
        assertTrue(ExtraTrust.certs[0].subjectX500Principal.name.contains("Root R46"))
        assertEquals(ExtraTrust.certs[0].subjectX500Principal, ExtraTrust.certs[0].issuerX500Principal) // raíz
        assertTrue(r36.subjectX500Principal.name.contains("DV R36"))
        assertEquals(r36.subjectX500Principal, hoja.issuerX500Principal)
        assertNotNull(ExtraTrust.lastError, ExtraTrust.socketFactory())
    }

    @Test fun gtdSinPuenteSeAceptaConLaRaizNueva() {
        assumeTrue("la hoja de GTD de la prueba ya venció", hoja.notAfter.time > System.currentTimeMillis())
        // Sin el puente (lo que mandaba a veces GTD), el «Android 13» la rechaza: el error de los reportes…
        assertTrue(rechaza(android13, arrayOf(hoja, r36)))
        // Con el puente la acepta, y Android (Conscrypt) se lo guarda: desde ahí acepta también sin el puente. Por eso al
        // abrir la app fallaba hasta que un servidor de GTD mandaba el puente, y después andaba todo («salir y volver»)
        android13.checkServerTrusted(arrayOf(hoja, r36, puente), "ECDHE_RSA")
        val recien = ExtraTrust.extraManager(listOf(cert("aaa.pem")))
        assertTrue(rechaza(recien, arrayOf(hoja, r36)))
        // …y con las raíces de la app se acepta (también si el servidor manda solo la hoja)
        val tm = ExtraTrust.wrap(ExtraTrust.extraManager(listOf(cert("aaa.pem"))))
        val antes = ExtraTrust.rescued
        tm.checkServerTrusted(arrayOf(hoja, r36), "ECDHE_RSA")
        tm.checkServerTrusted(arrayOf(hoja), "ECDHE_RSA")
        assertEquals(antes + 2, ExtraTrust.rescued)
        assertTrue(ExtraTrust.note().contains("*.gtd.cl"))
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
    }
}
