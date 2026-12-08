package dev.tvchile.app

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.Socket
import java.net.URL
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
import kotlin.math.abs

// 08-12 (1.9.406), CAUSA DE FONDO de los canales de GTD (El Gourmet, History, AXN, AMC, Nickelodeon, 13 Cable…) que en la
// TV se quedaban cargando o salían «caídos» con «Trust anchor for certification path not found»: el certificado de
// tv-mgmt.gtd.cl (*.gtd.cl, de Sectigo, desde agosto de 2026) es de la cadena NUEVA de Sectigo: el certificado →
// «Sectigo Public Server Authentication CA DV R36» → raíz «Sectigo Public Server Authentication Root R46». Android 13 y
// anteriores (y casi todas las TV box: Android 7–12) NO traen esa raíz (revisado en AOSP: recién está en las versiones
// nuevas de Android); solo se ve bien si el servidor manda además el «puente» (la misma R46 firmada por la raíz vieja
// «AAA Certificate Services», que sí traen). El filtro de Radware de GTD a veces lo manda y a veces no: por eso el mismo
// canal fallaba unos segundos y después partía, y por eso el «salir y volver» parecía arreglarlo.
//
// 1.9.408 (el usuario: «¿qué podemos hacer si vuelve a pasar, si cambian de certificado, quizá no GTD sino otro
// servidor?» → «haz lo mejor y lo que consuma menos recursos»): lo mismo, pero para CUALQUIER servidor. SOLO si Android
// rechaza un certificado (lo que Android acepta no pasa por aquí: 0 trabajo extra), en este orden:
//  1) las raíces de la app: las ACTUALES de Mozilla que le faltan a algún Android 7–14 (assets/raices_extra.pem, las arma
//     android/raices-extra.py; Let's Encrypt X1 en Android 7.0, Google Trust Services en 7–9, Sectigo R46…) + las de GTD;
//  2) los eslabones que la app ya aprendió (guardados en el equipo: 0 red);
//  3) como Chrome: cada certificado trae escrita la dirección de quien lo firmó («Authority Information Access»); la app
//     baja de ahí el eslabón que falta (http, ~2–6 KB, una sola vez en la vida del equipo), lo agrega y vuelve a revisar.
//     Con GTD habría bastado solo: la dirección de su intermedio lleva justo a los «puentes» hacia AAA/USERTrust.
// La cadena SIEMPRE tiene que terminar en una raíz de confianza (del equipo o de la lista de Mozilla): un certificado falso
// sigue rechazado y el nombre del sitio lo sigue revisando OkHttp. Lo bajado solo se guarda si sirvió.
// Además, si el certificado parece vencido o «todavía no válido», se pregunta la hora a Pages (http, sin certificados,
// como mucho 1 vez cada 30 min): si la del equipo está corrida, las pantallas de error lo dicen («la fecha y hora…»).
// Cada caso nuevo (salvado o rechazado) va 1 vez por servidor al reporte de tiempos («certificado» en /v1/diag).
// Consumo: 0 peticiones a la API; solo cuando un certificado falla: 1–3 bajadas chicas de certificados (una vez) y 1
// pedido de la hora a Pages (máx. 1 cada 30 min).
object ExtraTrust {
    private const val TAG = "ExtraTrust"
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
    private const val ASSET = "raices_extra.pem"
    private const val LEARNED_FILE = "eslabones.pem"
    private const val LEARNED_MAX = 40
    private const val AIA_MAX = 3                    // eslabones a bajar por cadena, como mucho
    private const val AIA_TIMEOUT_MS = 4000
    private const val AIA_RETRY_MS = 30 * 60_000L    // una dirección que falló no se vuelve a pedir antes
    private const val CLOCK_RETRY_MS = 30 * 60_000L
    private const val CLOCK_BAD_MS = 10 * 60_000L    // hora corrida más de 10 min = mal
    private const val AIA_OID = "1.3.6.1.5.5.7.1.1"
    private val CA_ISSUERS = byteArrayOf(0x2B, 6, 1, 5, 5, 7, 0x30, 2) // 1.3.6.1.5.5.7.48.2
    private val PEM = Regex("-----BEGIN CERTIFICATE-----[\\s\\S]+?-----END CERTIFICATE-----")
    private val robo = Build.FINGERPRINT == "robolectric"

    /** Contexto de la app (App.onCreate): para la lista de raíces (assets) y los eslabones guardados */
    @Volatile var ctx: Context? = null; internal set
    fun init(c: Context) { ctx = c.applicationContext }

    /** Las de GTD: la raíz Sectigo R46 y su intermedio DV R36 (sin contexto; las usan también las pruebas) */
    val certs: List<X509Certificate> by lazy { parse(SECTIGO_R46 + "\n" + SECTIGO_DV_R36) }

    fun parse(text: String): List<X509Certificate> {
        val cf = CertificateFactory.getInstance("X.509")
        return PEM.findAll(text).mapNotNull { m ->
            runCatching { cf.generateCertificate(ByteArrayInputStream(m.value.toByteArray())) as X509Certificate }.getOrNull()
        }.toList()
    }
    fun parse(input: InputStream): List<X509Certificate> = parse(input.bufferedReader().readText())

    // Raíces de Mozilla que faltan en algún Android (se leen recién al primer rechazo)
    @Volatile private var bundledCache: List<X509Certificate>? = null
    fun bundled(): List<X509Certificate> {
        bundledCache?.let { return it }
        val c = ctx ?: return emptyList()
        val l = runCatching { c.assets.open(ASSET).use { parse(it) } }
            .onFailure { Log.w(TAG, "sin raíces extra: $it") }.getOrDefault(emptyList())
        bundledCache = l
        return l
    }

    /** Revisor que confía SOLO en [anchors] */
    fun extraManager(anchors: List<X509Certificate> = certs): X509TrustManager {
        val ks = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null) }
        anchors.forEachIndexed { i, c -> ks.setCertificateEntry("extra$i", c) }
        val f = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        f.init(ks)
        return f.trustManagers.filterIsInstance<X509TrustManager>().first()
    }

    // El de la app: las de GTD + las de Mozilla. Se arma al primer rechazo (no al abrir la app)
    @Volatile private var defaultExtra: X509TrustManager? = null
    @Synchronized private fun defaultExtra(): X509TrustManager {
        defaultExtra?.let { return it }
        val roots = bundled()
        val tm = extraManager(certs + roots)
        if (roots.isNotEmpty()) defaultExtra = tm // sin contexto todavía: se vuelve a armar la próxima vez
        return tm
    }

    /** El revisor del sistema y, si rechaza, lo de la app ([extra]: solo para pruebas) */
    fun wrap(sys: X509TrustManager, extra: X509TrustManager? = null): X509TrustManager {
        val ex: () -> X509TrustManager = if (extra != null) ({ extra }) else ::defaultExtra
        return if (Build.VERSION.SDK_INT >= 24) PlusExt(sys, ex) else PlusBasic(sys, ex)
    }

    /** Para OkHttp: conexión segura con el revisor de arriba; null si algo falla (queda lo de siempre) */
    fun socketFactory(): Pair<SSLSocketFactory, X509TrustManager>? = runCatching {
        // Lo mismo que arma OkHttp por su cuenta (el revisor del sistema y «TLS»), sin piezas internas de OkHttp
        val f = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(null as KeyStore?) }
        val tm = wrap(f.trustManagers.filterIsInstance<X509TrustManager>().first())
        val ctx = SSLContext.getInstance("TLS")
        ctx.init(null, arrayOf(tm), null)
        ctx.socketFactory to tm
    }.onFailure { lastError = it.toString(); Log.w(TAG, "sin raíces extra: $it") }.getOrNull()
    @Volatile var lastError: String? = null; private set

    // Para los reportes: cuántas conexiones salvó y la última cadena rechazada de verdad
    @Volatile var rescued = 0; private set
    @Volatile var lastRescued: String? = null; private set
    @Volatile var lastRejected: String? = null; private set
    @Volatile var aiaFetches = 0; private set   // eslabones bajados de internet (para pruebas y reportes)

    fun describe(chain: Array<out X509Certificate>?): String =
        chain.orEmpty().take(4).joinToString(" > ") { c -> cn(c.subjectX500Principal.name) + " (de " + cn(c.issuerX500Principal.name) + ")" }
    private fun cn(dn: String) = Regex("CN=([^,]+)").find(dn)?.groupValues?.get(1) ?: dn.take(40)

    /** Una línea para los reportes de canales (vacía si no pasó nada) */
    fun note(): String = listOfNotNull(
        if (rescued > 0) "salvadas $rescued: ${lastRescued.orEmpty()}" else null,
        lastRejected?.let { "rechazada: $it" },
        if (clockWrong) "hora del equipo corrida ${clockSkewMs / 60_000} min" else null,
    ).joinToString(" | ")

    internal fun guard(chain: Array<X509Certificate>, authType: String, host: String?, extra: () -> X509TrustManager,
                       sys: (Array<X509Certificate>) -> Unit) {
        try { sys(chain) } catch (e: CertificateException) {
            val how = try { rescue(chain, authType, extra, sys) } catch (t: Throwable) { Log.w(TAG, "rescate: $t"); null }
            val what = "${host ?: "?"}: ${describe(chain)}".take(400)
            if (how == null) {
                lastRejected = what
                runCatching { checkClock(chain) }
                report(host, chain, e, null)
                throw e
            }
            rescued++
            lastRescued = "$what [$how]"
            report(host, chain, null, how)
        }
    }

    // ── Rescate: raíces de la app → eslabones guardados → bajar el que falta ───────────────────────────────────────
    private val busy = ThreadLocal<Boolean>()
    @Volatile var now: () -> Long = System::currentTimeMillis // las pruebas lo mueven

    private fun outOfDate(chain: Array<X509Certificate>): Boolean {
        val t = now()
        return chain.any { t < it.notBefore.time || t > it.notAfter.time }
    }

    internal fun rescue(chain: Array<X509Certificate>, authType: String, extra: () -> X509TrustManager,
                        sys: (Array<X509Certificate>) -> Unit): String? {
        if (chain.isEmpty()) return null
        fun ok(c: Array<X509Certificate>) = runCatching { sys(c) }.isSuccess || runCatching { extra().checkServerTrusted(c, authType) }.isSuccess
        if (runCatching { extra().checkServerTrusted(chain, authType) }.isSuccess) return "raíz de la app"
        // Vencido o «todavía no válido»: ningún eslabón nuevo lo arregla (es la hora del equipo o el certificado)
        if (outOfDate(chain)) return null
        val pool = chain.toMutableList()
        if (addKnown(pool, learned()) && ok(pool.toTypedArray())) return "eslabón guardado"
        if (busy.get() == true) return null // bajando un eslabón no se baja otro (no hay vueltas)
        busy.set(true)
        try {
            val got = ArrayList<X509Certificate>()
            val tried = HashSet<String>()
            repeat(AIA_MAX) {
                val url = missingAia(pool, tried) ?: return null
                tried += url
                val fresh = fetchCerts(url)?.filter { c -> pool.none { it == c } }.orEmpty()
                if (fresh.isEmpty()) return@repeat
                pool += fresh; got += fresh
                if (ok(pool.toTypedArray())) { learn(got); return "eslabón bajado" }
            }
        } finally { busy.remove() }
        return null
    }

    /** Agrega a [pool] los eslabones guardados que firman a alguno de la cadena (de a niveles). true si agregó alguno */
    private fun addKnown(pool: MutableList<X509Certificate>, known: List<X509Certificate>): Boolean {
        var added = false
        var grew = true
        while (grew) {
            grew = false
            for (k in known) {
                if (pool.any { it == k }) continue
                if (pool.any { it.issuerX500Principal == k.subjectX500Principal && it.issuerX500Principal != it.subjectX500Principal }) {
                    pool += k; grew = true; added = true
                }
            }
        }
        return added
    }

    /** La dirección del primer eslabón que falta, siguiendo la cadena desde el certificado del sitio */
    internal fun missingAia(pool: List<X509Certificate>, tried: Set<String>): String? {
        val seen = HashSet<X509Certificate>()
        fun walk(c: X509Certificate, depth: Int): String? {
            if (depth > 6 || !seen.add(c)) return null
            if (c.subjectX500Principal == c.issuerX500Principal) return null // raíz (sin firma de otro)
            val issuers = pool.filter { it != c && it.subjectX500Principal == c.issuerX500Principal }
            if (issuers.isEmpty()) return aiaUrls(c).firstOrNull { it !in tried && !failedRecently(it) }
            for (i in issuers) walk(i, depth + 1)?.let { return it }
            return null
        }
        return walk(pool[0], 0)
    }

    /** Las direcciones «CA Issuers» (http) que trae el certificado (extensión Authority Information Access) */
    fun aiaUrls(c: X509Certificate): List<String> = runCatching {
        val d = c.getExtensionValue(AIA_OID) ?: return emptyList()
        val octet = tlv(d, 0)                      // OCTET STRING
        val seq = tlv(d, octet.start)              // SEQUENCE OF AccessDescription
        val out = ArrayList<String>()
        var p = seq.start
        while (p < seq.end) {
            val ad = tlv(d, p); p = ad.end
            val oid = tlv(d, ad.start)
            val name = tlv(d, oid.end)
            if (oid.tag == 0x06 && d.copyOfRange(oid.start, oid.end).contentEquals(CA_ISSUERS) && name.tag == 0x86) {
                val u = String(d, name.start, name.end - name.start, Charsets.US_ASCII)
                if (u.startsWith("http://")) out += u
            }
        }
        out
    }.getOrDefault(emptyList())

    private class Tlv(val tag: Int, val start: Int, val end: Int)
    private fun tlv(d: ByteArray, pos: Int): Tlv {
        val tag = d[pos].toInt() and 0xFF
        var len = d[pos + 1].toInt() and 0xFF
        var start = pos + 2
        if (len >= 0x80) {
            val n = len and 0x7F
            require(n in 1..3)
            len = 0
            repeat(n) { len = (len shl 8) or (d[start].toInt() and 0xFF); start++ }
        }
        require(start + len <= d.size)
        return Tlv(tag, start, start + len)
    }

    // ── Bajar un eslabón (una vez por dirección; los que fallan esperan 30 min) ────────────────────────────────────
    /** Cómo se baja (las pruebas lo cambian). null = no se pudo */
    @Volatile var fetcher: (String) -> ByteArray? = ::httpGet
    private val fetched = HashMap<String, List<X509Certificate>>()
    private val failedAt = HashMap<String, Long>()
    private val fetchLock = Any()

    private fun failedRecently(url: String) = synchronized(fetchLock) {
        failedAt[url]?.let { SystemClock.elapsedRealtime() - it < AIA_RETRY_MS } ?: false
    }

    private fun fetchCerts(url: String): List<X509Certificate>? = synchronized(fetchLock) {
        fetched[url]?.let { return it }
        if (failedRecently(url)) return null
        val bytes = runCatching { fetcher(url) }.getOrNull()
        val certs = bytes?.let { readCerts(it) }.orEmpty()
        if (certs.isEmpty()) { failedAt[url] = SystemClock.elapsedRealtime(); return null }
        aiaFetches++
        fetched[url] = certs
        certs
    }

    /** Un certificado (DER o PEM) o varios (PKCS#7 «.p7c», como los de Sectigo) */
    fun readCerts(b: ByteArray): List<X509Certificate> {
        val cf = CertificateFactory.getInstance("X.509")
        runCatching { cf.generateCertificates(ByteArrayInputStream(b)).filterIsInstance<X509Certificate>() }
            .getOrNull()?.takeIf { it.isNotEmpty() }?.let { return it }
        return runCatching { cf.generateCertPath(ByteArrayInputStream(b), "PKCS7").certificates.filterIsInstance<X509Certificate>() }
            .getOrDefault(emptyList())
    }

    private fun httpGet(url: String): ByteArray? {
        if (robo) return null // en las pruebas no sale nada a internet
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = AIA_TIMEOUT_MS; c.readTimeout = AIA_TIMEOUT_MS; c.useCaches = false
        try {
            if (c.responseCode != 200) return null
            return c.inputStream.use { readMax(it, 128 * 1024) }
        } finally { c.disconnect() }
    }

    private fun readMax(i: InputStream, max: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            val n = i.read(buf); if (n < 0) break
            out.write(buf, 0, n)
            if (out.size() > max) return null
        }
        return out.toByteArray()
    }

    // ── Eslabones aprendidos (en el equipo, para siempre; máx. 40) ──────────────────────────────────────────────────
    /** Carpeta donde se guardan (las pruebas la cambian); si no, la de la app */
    @Volatile var storeDir: File? = null
    private var learnedCache: MutableList<X509Certificate>? = null
    private fun dir(): File? = storeDir ?: ctx?.filesDir

    @Synchronized private fun learned(): MutableList<X509Certificate> {
        learnedCache?.let { return it }
        val d = dir() ?: return mutableListOf()
        val l = File(d, LEARNED_FILE).takeIf { it.exists() }
            ?.let { f -> runCatching { parse(f.readText()) }.getOrNull() }.orEmpty().toMutableList()
        learnedCache = l
        return l
    }

    @Synchronized private fun learn(certs: List<X509Certificate>) {
        val l = learned()
        var changed = false
        for (c in certs) if (c.basicConstraints >= 0 && l.none { it == c }) { l += c; changed = true }
        while (l.size > LEARNED_MAX) l.removeAt(0)
        val d = dir() ?: return
        if (!changed) return
        runCatching {
            val tmp = File(d, "$LEARNED_FILE.tmp")
            tmp.writeText(l.joinToString("\n") { pem(it) })
            if (!tmp.renameTo(File(d, LEARNED_FILE))) tmp.delete()
        }
    }

    private fun pem(c: X509Certificate) =
        "-----BEGIN CERTIFICATE-----\n" + Base64.encodeToString(c.encoded, Base64.DEFAULT) + "-----END CERTIFICATE-----\n"

    /** Para las pruebas: olvida lo que está en memoria (lo guardado en el equipo queda) */
    internal fun forgetMemory() {
        synchronized(this) { learnedCache = null; defaultExtra = null }
        synchronized(fetchLock) { fetched.clear(); failedAt.clear() }
        reported.clear()
        clockSkewMs = 0L; clockBase = 0L; clockChecked = 0L
    }

    // ── Hora del equipo ────────────────────────────────────────────────────────────────────────────────────────────
    /** Diferencia entre la hora del equipo y la de verdad (ms; + = adelantado), medida al fallar un certificado por fecha */
    @Volatile var clockSkewMs = 0L; private set
    @Volatile private var clockBase = 0L    // hora del equipo − tiempo desde que se encendió, al medir
    @Volatile private var clockChecked = 0L // SystemClock.elapsedRealtime() de la última medición
    /** Cómo se pregunta la hora de verdad (las pruebas lo cambian). null = no se pudo */
    @Volatile var serverTime: () -> Long? = ::pagesTime

    /** La hora del equipo está corrida (y nadie la cambió desde que se midió): las pantallas de error lo dicen */
    val clockWrong: Boolean get() =
        abs(clockSkewMs) > CLOCK_BAD_MS && abs((now() - SystemClock.elapsedRealtime()) - clockBase) < CLOCK_BAD_MS

    internal fun checkClock(chain: Array<X509Certificate>) {
        if (!outOfDate(chain)) return
        val t = now()
        val el = SystemClock.elapsedRealtime()
        val base = t - el
        // Ya medida hace poco y nadie cambió la hora del equipo: no se vuelve a preguntar
        if (clockChecked != 0L && el - clockChecked < CLOCK_RETRY_MS && abs(base - clockBase) < CLOCK_BAD_MS) return
        if (busy.get() == true) return
        clockChecked = el
        busy.set(true)
        val real = try { serverTime() } catch (e: Throwable) { null } finally { busy.remove() } ?: return
        clockSkewMs = t - real
        clockBase = base
    }

    // La hora de Cloudflare Pages por http (la respuesta trae «Date»; no hay certificado que revisar). 0 Worker/D1
    private fun pagesTime(): Long? {
        if (robo) return null
        val c = URL("http://tvchile.pages.dev/").openConnection() as HttpURLConnection
        c.connectTimeout = AIA_TIMEOUT_MS; c.readTimeout = AIA_TIMEOUT_MS; c.useCaches = false
        c.instanceFollowRedirects = false
        try { c.responseCode; return c.date.takeIf { it > 0 } } finally { c.disconnect() }
    }

    // ── Reportes: 1 vez por servidor y resultado en cada apertura ─────────────────────────────────────────────────
    private val reported: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())
    private fun report(host: String?, chain: Array<X509Certificate>, e: Throwable?, how: String?) {
        val c = ctx ?: return
        val who = host ?: chain.firstOrNull()?.let { cn(it.subjectX500Principal.name) } ?: "?"
        if (!reported.add("$who|${how ?: "x"}")) return
        runCatching {
            val ev = JSONObject().put("host", who).put("cadena", describe(chain).take(500))
                .put("resultado", how ?: "rechazada").put("android", Build.VERSION.SDK_INT)
            if (e != null) ev.put("error", generateSequence(e) { it.cause }.take(4).joinToString(" ← ") { "${it.javaClass.simpleName}: ${it.message}" }.take(400))
            if (clockSkewMs != 0L) ev.put("horaCorridaMin", clockSkewMs / 60_000)
            ev.put("cert", note().take(300))
            TimingReport.add(c, "certificado", ev)
        }
    }

    private class PlusBasic(private val sys: X509TrustManager, private val extra: () -> X509TrustManager) : X509TrustManager {
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) =
            guard(chain, authType, null, extra) { c -> sys.checkServerTrusted(c, authType) }
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = sys.checkClientTrusted(chain, authType)
        override fun getAcceptedIssuers(): Array<X509Certificate> = sys.acceptedIssuers
    }

    // Android 7+: se mantiene el camino del sistema con el sitio (Socket/SSLEngine), como sin el envoltorio
    private class PlusExt(private val sys: X509TrustManager, private val extra: () -> X509TrustManager) : X509ExtendedTrustManager() {
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) =
            guard(chain, authType, null, extra) { c -> sys.checkServerTrusted(c, authType) }
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String, socket: Socket?) =
            guard(chain, authType, (socket as? SSLSocket)?.let { s -> runCatching { s.handshakeSession?.peerHost }.getOrNull() }, extra) { c ->
                if (sys is X509ExtendedTrustManager) sys.checkServerTrusted(c, authType, socket) else sys.checkServerTrusted(c, authType)
            }
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String, engine: SSLEngine?) =
            guard(chain, authType, engine?.peerHost, extra) { c ->
                if (sys is X509ExtendedTrustManager) sys.checkServerTrusted(c, authType, engine) else sys.checkServerTrusted(c, authType)
            }
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = sys.checkClientTrusted(chain, authType)
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String, socket: Socket?) =
            if (sys is X509ExtendedTrustManager) sys.checkClientTrusted(chain, authType, socket) else sys.checkClientTrusted(chain, authType)
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String, engine: SSLEngine?) =
            if (sys is X509ExtendedTrustManager) sys.checkClientTrusted(chain, authType, engine) else sys.checkClientTrusted(chain, authType)
        override fun getAcceptedIssuers(): Array<X509Certificate> = sys.acceptedIssuers
    }
}
