package net.calibredroid.server

import java.io.File
import java.io.IOException
import java.security.KeyFactory
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.time.Instant
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocketFactory

/** The server's key and certificate for HTTPS. */
class TlsIdentity(val privateKey: PrivateKey, val certificate: X509Certificate) {

    /** "AB:CD:…", what browsers show as the SHA-256 fingerprint, to check the certificate by eye. */
    val sha256Fingerprint: String get() = fingerprint(certificate)

    /** Only TLS 1.2 and 1.3 (TLS 1.3 needs Android 10). */
    val protocols: Array<String>
        get() = SSLContext.getDefault().supportedSSLParameters.protocols
            .filter { it == "TLSv1.2" || it == "TLSv1.3" }.toTypedArray()

    fun serverSocketFactory(): SSLServerSocketFactory {
        val password = "calibredroid".toCharArray() // in memory only
        val keyStore = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setKeyEntry("server", privateKey, password, arrayOf(certificate))
        }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keyStore, password) }
        return SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, null) }.serverSocketFactory
    }

    companion object {
        fun fingerprint(cert: X509Certificate): String =
            MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString(":") { "%02X".format(it) }
    }
}

/**
 * Keeps the self-signed identity in app storage ([dir]/key.pk8 and cert.der), so the
 * certificate, and the fingerprint people have accepted, stay the same across restarts.
 * A new one is made when none exists, when it expires within 30 days, or on request.
 */
class TlsIdentityStore(private val dir: File, private val clock: () -> Instant = Instant::now) {
    private val keyFile = File(dir, "key.pk8")
    private val certFile = File(dir, "cert.der")

    @Synchronized
    fun load(): TlsIdentity? {
        if (!keyFile.isFile || !certFile.isFile) return null
        return try {
            val cert = CertificateFactory.getInstance("X.509").generateCertificate(certFile.inputStream().buffered()) as X509Certificate
            val key = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes()))
            TlsIdentity(key, cert)
        } catch (e: Exception) {
            null // damaged: a new one is made
        }
    }

    /** The stored identity, or a new one naming [addresses] (the phone's IP addresses). */
    @Synchronized
    fun getOrCreate(addresses: List<String>): TlsIdentity {
        val existing = load()
        val renewBy = clock().plusSeconds(30L * 24 * 3600)
        if (existing != null && existing.certificate.notAfter.toInstant().isAfter(renewBy)) return existing
        return regenerate(addresses)
    }

    /** Makes a new key and certificate, e.g. after the phone's address changed. */
    @Synchronized
    fun regenerate(addresses: List<String>): TlsIdentity {
        val (keys, cert) = SelfSignedCertificate.generate("Calibredroid", addresses + listOf("127.0.0.1", "::1"), now = clock())
        dir.mkdirs()
        write(keyFile, keys.private.encoded)
        write(certFile, cert.encoded)
        return TlsIdentity(keys.private, cert)
    }

    private fun write(f: File, bytes: ByteArray) {
        val tmp = File(f.path + ".tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(f)) {
            f.delete()
            if (!tmp.renameTo(f)) throw IOException("Could not save ${f.name}")
        }
    }
}
