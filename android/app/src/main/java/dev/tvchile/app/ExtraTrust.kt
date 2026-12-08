package dev.tvchile.app

import android.os.Build
import java.io.ByteArrayInputStream
import java.net.Socket
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedTrustManager
import javax.net.ssl.X509TrustManager

// 08-12 (1.9.406), CAUSA DE FONDO de los canales de GTD (El Gourmet, History, AXN, AMC, Nickelodeon, 13 Cable…) que en la
// TV se quedaban cargando o salían «caídos» con «Trust anchor for certification path not found»: el certificado de
// tv-mgmt.gtd.cl (*.gtd.cl, de Sectigo, desde agosto de 2026) es de la cadena NUEVA de Sectigo: el certificado →
// «Sectigo Public Server Authentication CA DV R36» → raíz «Sectigo Public Server Authentication Root R46». Android 13 y
// anteriores (y casi todas las TV box: Android 7–12) NO traen esa raíz (revisado en AOSP: recién está en las versiones
// nuevas de Android); solo se ve bien si el servidor manda además el «puente» (la misma R46 firmada por la raíz vieja
// «AAA Certificate Services», que sí traen). El filtro de Radware de GTD a veces lo manda y a veces no: por eso el mismo
// canal fallaba unos segundos y después partía, y por eso el «salir y volver» parecía arreglarlo. Ahora la app trae esa
// raíz y ese intermedio (los oficiales de Sectigo: comprobados con su sitio y con SSL Labs) y, SOLO si Android rechaza un
// certificado, lo vuelve a revisar con ellos. Lo que Android acepta no cambia; un certificado falso sigue rechazado (el
// nombre del sitio lo revisa OkHttp aparte). Consumo: 0 peticiones.
object ExtraTrust {
    private const val SECTIGO_R46 = """
-----BEGIN CERTIFICATE-----
MIIFijCCA3KgAwIBAgIQdY39i658BwD6qSWn4cetFDANBgkqhkiG9w0BAQwFADBf
MQswCQYDVQQGEwJHQjEYMBYGA1UEChMPU2VjdGlnbyBMaW1pdGVkMTYwNAYDVQQD
Ey1TZWN0aWdvIFB1YmxpYyBTZXJ2ZXIgQXV0aGVudGljYXRpb24gUm9vdCBSNDYw
HhcNMjEwMzIyMDAwMDAwWhcNNDYwMzIxMjM1OTU5WjBfMQswCQYDVQQGEwJHQjEY
MBYGA1UEChMPU2VjdGlnbyBMaW1pdGVkMTYwNAYDVQQDEy1TZWN0aWdvIFB1Ymxp
YyBTZXJ2ZXIgQXV0aGVudGljYXRpb24gUm9vdCBSNDYwggIiMA0GCSqGSIb3DQEB
AQUAA4ICDwAwggIKAoICAQCTvtU2UnXYASOgHEdCSe5jtrch/cSV1UgrJnwUUxDa
ef0rty2k1Cz66jLdScK5vQ9IPXtamFSvnl0xdE8H/FAh3aTPaE8bEmNtJZlMKpnz
SDBh+oF8HqcIStw+KxwfGExxqjWMrfhu6DtK2eWUAtaJhBOqbchPM8xQljeSM9xf
iOefVNlI8JhD1mb9nxc4Q8UBUQvX4yMPFF1bFOdLvt30yNoDN9HWOaEhUTCDsG3X
ME6WW5HwcCSrv0WBZEMNvSE6Lzzpng3LILVCJ8zab5vuZDCQOc2TZYEhMbUjUDM3
IuM47fgxMMxF/mL50V0yeUKH32rMVhlATc6qu/m1dkmU8Sf4kaWD5QazYw6A3OAS
VYCmO2a0OYctyPDQ0RTp5A1NDvZdV3LFOxxHVp3i1fuBYYzMTYCQNFu31xR13NgE
SJ/AwSiItOkcyqex8Va3e0lMWeUgFaiEAin6OJRpmkkGj80feRQXEgyDet4fsZfu
+Zd4KKTIRJLpfSYFplhym3kT2BFfrsU4YjRosoYwjviQYZ4ybPUHNs2iTG7sijbt
8uaZFURww3y8nDnAtOFr94MlI1fZEoDlSfB1D++N6xybVCi0ITz8fAr/73trdf+L
HaAZBav6+CuBQug4urv7qv094PPK306Xlynt8xhW6aWWrL3DkJiy4Pmi1KZHQ3xt
zwIDAQABo0IwQDAdBgNVHQ4EFgQUVnNYZJX5khqwEioEYnmhQBWIIUkwDgYDVR0P
AQH/BAQDAgGGMA8GA1UdEwEB/wQFMAMBAf8wDQYJKoZIhvcNAQEMBQADggIBAC9c
mTz8Bl6MlC5w6tIyMY208FHVvArzZJ8HXtXBc2hkeqK5Duj5XYUtqDdFqij0lgVQ
YKlJfp/imTYpE0RHap1VIDzYm/EDMrraQKFz6oOht0SmDpkBm+S8f74TlH7Kph52
gDY9hAaLMyZlbcp+nv4fjFg4exqDsQ+8FxG75gbMY/qB8oFM2gsQa6H61SilzwZA
Fv97fRheORKkU55+MkIQpiGRqRxOF3yEvJ+M0ejf5lG5Nkc/kLnHvALcWxxPDkjB
JYOcCj+esQMzEhonrPcibCTRAUH4WAP+JWgiH5paPHxsnnVI84HxZmduTILA7rpX
DhjvLpr3Etiga+kFpaHpaPi8TD8SHkXoUsCjvxInebnMMTzD9joiFgOgyY9mpFui
TdaBJQbpdqQACj7LzTWb4OE4y2BThihCQRxEV+ioratF4yUQvNs+ZUH7G6aXD+u5
dHn5HrwdVw1Hr8Mvn4dGp+smWg9WY7ViYG4A++MnESLn/pmPNPW56MORcr3Ywx65
LvKRRFHQV80MNNVIIb/bE/FmJUNS0nAiNs2fxBx1IK1jcmMGDw4nztJqDby1ORrp
0XZ60Vzk50lJLVU3aPAaOpg+VBeHVOmmJ1CJeyAvP/+/oYtKR5j/K3tJPsMpRmAY
QqszKbrAKbkTidOIijlBO8n9pu0f9GBj39ItVQGL
-----END CERTIFICATE-----

subject=C = GB, O = Sectigo Limited, CN = Sectigo Public Server Authentication Root R46
issuer=C = GB, ST = Greater Manchester, L = Salford, O = Comodo CA Limited, CN = AAA Certificate Services
"""
    private const val SECTIGO_DV_R36 = """
-----BEGIN CERTIFICATE-----
MIIGTDCCBDSgAwIBAgIQOXpmzCdWNi4NqofKbqvjsTANBgkqhkiG9w0BAQwFADBf
MQswCQYDVQQGEwJHQjEYMBYGA1UEChMPU2VjdGlnbyBMaW1pdGVkMTYwNAYDVQQD
Ey1TZWN0aWdvIFB1YmxpYyBTZXJ2ZXIgQXV0aGVudGljYXRpb24gUm9vdCBSNDYw
HhcNMjEwMzIyMDAwMDAwWhcNMzYwMzIxMjM1OTU5WjBgMQswCQYDVQQGEwJHQjEY
MBYGA1UEChMPU2VjdGlnbyBMaW1pdGVkMTcwNQYDVQQDEy5TZWN0aWdvIFB1Ymxp
YyBTZXJ2ZXIgQXV0aGVudGljYXRpb24gQ0EgRFYgUjM2MIIBojANBgkqhkiG9w0B
AQEFAAOCAY8AMIIBigKCAYEAljZf2HIz7+SPUPQCQObZYcrxLTHYdf1ZtMRe7Yeq
RPSwygz16qJ9cAWtWNTcuICc++p8Dct7zNGxCpqmEtqifO7NvuB5dEVexXn9RFFH
12Hm+NtPRQgXIFjx6MSJcNWuVO3XGE57L1mHlcQYj+g4hny90aFh2SCZCDEVkAja
EMMfYPKuCjHuuF+bzHFb/9gV8P9+ekcHENF2nR1efGWSKwnfG5RawlkaQDpRtZTm
M64TIsv/r7cyFO4nSjs1jLdXYdz5q3a4L0NoabZfbdxVb+CUEHfB0bpulZQtH1Rv
38e/lIdP7OTTIlZh6OYL6NhxP8So0/sht/4J9mqIGxRFc0/pC8suja+wcIUna0HB
pXKfXTKpzgis+zmXDL06ASJf5E4A2/m+Hp6b84sfPAwQ766rI65mh50S0Di9E3Pn
2WcaJc+PILsBmYpgtmgWTR9eV9otfKRUBfzHUHcVgarub/XluEpRlTtZudU5xbFN
xx/DgMrXLUAPaI60fZ6wA+PTAgMBAAGjggGBMIIBfTAfBgNVHSMEGDAWgBRWc1hk
lfmSGrASKgRieaFAFYghSTAdBgNVHQ4EFgQUaMASFhgOr872h6YyV6NGUV3LBycw
DgYDVR0PAQH/BAQDAgGGMBIGA1UdEwEB/wQIMAYBAf8CAQAwHQYDVR0lBBYwFAYI
KwYBBQUHAwEGCCsGAQUFBwMCMBsGA1UdIAQUMBIwBgYEVR0gADAIBgZngQwBAgEw
VAYDVR0fBE0wSzBJoEegRYZDaHR0cDovL2NybC5zZWN0aWdvLmNvbS9TZWN0aWdv
UHVibGljU2VydmVyQXV0aGVudGljYXRpb25Sb290UjQ2LmNybDCBhAYIKwYBBQUH
AQEEeDB2ME8GCCsGAQUFBzAChkNodHRwOi8vY3J0LnNlY3RpZ28uY29tL1NlY3Rp
Z29QdWJsaWNTZXJ2ZXJBdXRoZW50aWNhdGlvblJvb3RSNDYucDdjMCMGCCsGAQUF
BzABhhdodHRwOi8vb2NzcC5zZWN0aWdvLmNvbTANBgkqhkiG9w0BAQwFAAOCAgEA
YtOC9Fy+TqECFw40IospI92kLGgoSZGPOSQXMBqmsGWZUQ7rux7cj1du6d9rD6C8
ze1B2eQjkrGkIL/OF1s7vSmgYVafsRoZd/IHUrkoQvX8FZwUsmPu7amgBfaY3g+d
q1x0jNGKb6I6Bzdl6LgMD9qxp+3i7GQOnd9J8LFSietY6Z4jUBzVoOoz8iAU84OF
h2HhAuiPw1ai0VnY38RTI+8kepGWVfGxfBWzwH9uIjeooIeaosVFvE8cmYUB4TSH
5dUyD0jHct2+8ceKEtIoFU/FfHq/mDaVnvcDCZXtIgitdMFQdMZaVehmObyhRdDD
4NQCs0gaI9AAgFj4L9QtkARzhQLNyRf87Kln+YU0lgCGr9HLg3rGO8q+Y4ppLsOd
unQZ6ZxPNGIfOApbPVf5hCe58EZwiWdHIMn9lPP6+F404y8NNugbQixBber+x536
WrZhFZLjEkhp7fFXf9r32rNPfb74X/U90Bdy4lzp3+X1ukh1BuMxA/EEhDoTOS3l
7ABvc7BYSQubQ2490OcdkIzUh3ZwDrakMVrbaTxUM2p24N6dB+ns2zptWCva6jzW
r8IWKIMxzxLPv5Kt3ePKcUdvkBU/smqujSczTzzSjIoR5QqQA6lN1ZRSnuHIWCvh
JEltkYnTAH41QJ6SAWO66GrrUESwN/cgZzL4JLEqz1Y=
-----END CERTIFICATE-----
"""

    /** Las raíces e intermedios extra (los usan también las pruebas) */
    val certs: List<X509Certificate> by lazy {
        val cf = CertificateFactory.getInstance("X.509")
        listOf(SECTIGO_R46, SECTIGO_DV_R36).map { pem -> cf.generateCertificate(ByteArrayInputStream(pem.trim().toByteArray())) as X509Certificate }
    }

    /** Revisor que confía SOLO en [certs] */
    fun extraManager(anchors: List<X509Certificate> = certs): X509TrustManager {
        val ks = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null) }
        anchors.forEachIndexed { i, c -> ks.setCertificateEntry("extra$i", c) }
        val f = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        f.init(ks)
        return f.trustManagers.filterIsInstance<X509TrustManager>().first()
    }

    /** El revisor del sistema y, si rechaza, el de [certs] */
    fun wrap(sys: X509TrustManager, extra: X509TrustManager = extraManager()): X509TrustManager =
        if (Build.VERSION.SDK_INT >= 24) PlusExt(sys, extra) else PlusBasic(sys, extra)

    /** Para OkHttp: conexión segura con el revisor de arriba; null si algo falla (queda lo de siempre) */
    fun socketFactory(): Pair<SSLSocketFactory, X509TrustManager>? = runCatching {
        // Lo mismo que arma OkHttp por su cuenta (el revisor del sistema y «TLS»), sin piezas internas de OkHttp
        val f = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(null as KeyStore?) }
        val tm = wrap(f.trustManagers.filterIsInstance<X509TrustManager>().first())
        val ctx = SSLContext.getInstance("TLS")
        ctx.init(null, arrayOf(tm), null)
        ctx.socketFactory to tm
    }.onFailure { lastError = it.toString(); android.util.Log.w("ExtraTrust", "sin raíces extra: $it") }.getOrNull()
    @Volatile var lastError: String? = null; private set

    // Para los reportes: cuántas conexiones salvó y la última cadena rechazada de verdad
    @Volatile var rescued = 0; private set
    @Volatile var lastRescued: String? = null; private set
    @Volatile var lastRejected: String? = null; private set

    fun describe(chain: Array<out X509Certificate>?): String =
        chain.orEmpty().take(4).joinToString(" > ") { c -> cn(c.subjectX500Principal.name) + " (de " + cn(c.issuerX500Principal.name) + ")" }
    private fun cn(dn: String) = Regex("CN=([^,]+)").find(dn)?.groupValues?.get(1) ?: dn.take(40)

    /** Una línea para los reportes de canales (vacía si no pasó nada) */
    fun note(): String = listOfNotNull(
        if (rescued > 0) "salvadas $rescued: ${lastRescued.orEmpty()}" else null,
        lastRejected?.let { "rechazada: $it" },
    ).joinToString(" | ")

    internal fun guard(chain: Array<X509Certificate>, authType: String, host: String?, extra: X509TrustManager, sysCheck: () -> Unit) {
        try { sysCheck() } catch (e: CertificateException) {
            try { extra.checkServerTrusted(chain, authType) } catch (e2: CertificateException) {
                lastRejected = "${host ?: "?"}: ${describe(chain)}".take(400)
                throw e
            }
            rescued++
            lastRescued = "${host ?: "?"}: ${describe(chain)}".take(400)
        }
    }

    private class PlusBasic(private val sys: X509TrustManager, private val extra: X509TrustManager) : X509TrustManager {
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = guard(chain, authType, null, extra) { sys.checkServerTrusted(chain, authType) }
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = sys.checkClientTrusted(chain, authType)
        override fun getAcceptedIssuers(): Array<X509Certificate> = sys.acceptedIssuers
    }

    // Android 7+: se mantiene el camino del sistema con el sitio (Socket/SSLEngine), como sin el envoltorio
    private class PlusExt(private val sys: X509TrustManager, private val extra: X509TrustManager) : X509ExtendedTrustManager() {
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = guard(chain, authType, null, extra) { sys.checkServerTrusted(chain, authType) }
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String, socket: Socket?) =
            guard(chain, authType, (socket as? SSLSocket)?.let { s -> runCatching { s.handshakeSession?.peerHost }.getOrNull() }, extra) {
                if (sys is X509ExtendedTrustManager) sys.checkServerTrusted(chain, authType, socket) else sys.checkServerTrusted(chain, authType)
            }
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String, engine: SSLEngine?) =
            guard(chain, authType, engine?.peerHost, extra) {
                if (sys is X509ExtendedTrustManager) sys.checkServerTrusted(chain, authType, engine) else sys.checkServerTrusted(chain, authType)
            }
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = sys.checkClientTrusted(chain, authType)
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String, socket: Socket?) =
            if (sys is X509ExtendedTrustManager) sys.checkClientTrusted(chain, authType, socket) else sys.checkClientTrusted(chain, authType)
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String, engine: SSLEngine?) =
            if (sys is X509ExtendedTrustManager) sys.checkClientTrusted(chain, authType, engine) else sys.checkClientTrusted(chain, authType)
        override fun getAcceptedIssuers(): Array<X509Certificate> = sys.acceptedIssuers
    }
}
