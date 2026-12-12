package net.calibredroid.network

import okhttp3.OkHttpClient
import okhttp3.internal.tls.OkHostnameVerifier
import java.net.InetSocketAddress
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * Trust for servers with a self-signed certificate, such as another phone sharing its
 * Calibredroid library over HTTPS: the user checks the certificate's SHA-256 fingerprint
 * once, and from then on exactly that certificate is accepted for that server
 * ("trust on first use"). Every other certificate goes through the normal checks.
 */
object CertificatePins {

    fun fingerprint(cert: X509Certificate): String =
        MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString(":") { "%02X".format(it) }

    private fun normalize(pin: String) = pin.uppercase().filter { it.isLetterOrDigit() }

    /** The platform's trust manager (on Android it follows the app's network security config). */
    private fun systemTrustManager(): X509TrustManager =
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).run {
            init(null as KeyStore?)
            trustManagers.filterIsInstance<X509TrustManager>().first()
        }

    /** Trusts what the system trusts, plus the certificate with fingerprint [pin]. */
    fun trustManager(pin: String): X509TrustManager {
        val system = systemTrustManager()
        val wanted = normalize(pin)
        return object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) = system.checkClientTrusted(chain, authType)
            override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
                if (chain.isNotEmpty() && normalize(fingerprint(chain[0])) == wanted) {
                    chain[0].checkValidity()
                    return
                }
                system.checkServerTrusted(chain, authType)
            }
            override fun getAcceptedIssuers(): Array<X509Certificate> = system.acceptedIssuers
        }
    }

    /** The pinned certificate is accepted whatever address it names (the phone's address may change). */
    fun hostnameVerifier(pin: String): HostnameVerifier {
        val wanted = normalize(pin)
        return HostnameVerifier { host, session ->
            val leaf = session.peerCertificates.firstOrNull() as? X509Certificate
            (leaf != null && normalize(fingerprint(leaf)) == wanted) || OkHostnameVerifier.verify(host, session)
        }
    }

    /** Makes [builder] trust the certificate with fingerprint [pin] (when not blank). */
    fun apply(builder: OkHttpClient.Builder, pin: String): OkHttpClient.Builder {
        if (pin.isBlank()) return builder
        val tm = trustManager(pin)
        val ctx = SSLContext.getInstance("TLS").apply { init(null, arrayOf(tm), null) }
        return builder.sslSocketFactory(ctx.socketFactory, tm).hostnameVerifier(hostnameVerifier(pin))
    }

    /** True when [e] (or a cause) is a TLS failure, e.g. an untrusted certificate. */
    fun isTlsFailure(e: Throwable): Boolean =
        generateSequence(e) { it.cause }.take(10).any { it is SSLException || it is CertificateException }

    /**
     * Connects to [host]:[port] and returns the certificate it presents, without trusting it,
     * so the user can compare its fingerprint with the one the other device shows.
     * Blocking: call from a background thread.
     */
    fun fetchCertificate(host: String, port: Int, timeoutMs: Int = 10_000): X509Certificate {
        val acceptAll = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) = Unit
            override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val ctx = SSLContext.getInstance("TLS").apply { init(null, arrayOf(acceptAll), null) }
        (ctx.socketFactory.createSocket() as SSLSocket).use { socket ->
            socket.connect(InetSocketAddress(host, port), timeoutMs)
            socket.soTimeout = timeoutMs
            socket.startHandshake()
            return socket.session.peerCertificates.first() as X509Certificate
        }
    }
}
