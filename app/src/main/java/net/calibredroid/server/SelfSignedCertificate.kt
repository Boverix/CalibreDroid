package net.calibredroid.server

import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.net.InetAddress
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Makes a self-signed X.509 v3 server certificate with the JDK's own APIs (available on
 * Android too), so no BouncyCastle is needed: the DER structure is written here.
 *
 * The certificate names the phone's addresses (subjectAltName), is for TLS servers only
 * (not a CA), and uses RSA 2048 with SHA-256, which every TLS client supports.
 */
object SelfSignedCertificate {

    /** 825 days: the longest validity that Apple platforms accept for server certificates. */
    const val VALID_DAYS = 825L

    fun generate(
        commonName: String,
        ipAddresses: List<String>,
        dnsNames: List<String> = listOf("localhost"),
        now: Instant = Instant.now(),
        keyPair: KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair(),
    ): Pair<KeyPair, X509Certificate> {
        val sha256WithRsa = seq(oid("1.2.840.113549.1.1.11"), byteArrayOf(0x05, 0x00))
        val name = seq(
            set(seq(oid("2.5.4.3"), utf8(commonName))),
            set(seq(oid("2.5.4.10"), utf8("Calibredroid"))),
        )
        val serial = BigInteger(63, SecureRandom()).add(BigInteger.ONE)
        val sanEntries = ipAddresses.distinct().mapNotNull { ip ->
            // Literal addresses only, so that InetAddress never looks up a name.
            val literal = IPV4.matches(ip) || (':' in ip && ip.all { it == ':' || it.isDigit() || it.lowercaseChar() in 'a'..'f' })
            if (!literal) null
            else runCatching { tlv(0x87, InetAddress.getByName(ip).address) }.getOrNull()
        } + dnsNames.distinct().map { tlv(0x82, it.toByteArray(Charsets.US_ASCII)) }

        val extensions = seq(
            // subjectAltName: the names a client checks against the address it connected to.
            seq(oid("2.5.29.17"), octets(seq(*sanEntries.toTypedArray()))),
            // basicConstraints: critical, not a CA.
            seq(oid("2.5.29.19"), bool(true), octets(seq())),
            // keyUsage: critical, digitalSignature + keyEncipherment.
            seq(oid("2.5.29.15"), bool(true), octets(tlv(0x03, byteArrayOf(0x05, 0xA0.toByte())))),
            // extendedKeyUsage: TLS server authentication.
            seq(oid("2.5.29.37"), octets(seq(oid("1.3.6.1.5.5.7.3.1")))),
        )
        val tbs = seq(
            tlv(0xA0, integer(BigInteger.valueOf(2))), // v3
            integer(serial),
            sha256WithRsa,
            name,
            seq(time(now.minusSeconds(24 * 3600)), time(now.plusSeconds(VALID_DAYS * 24 * 3600))),
            name,
            keyPair.public.encoded, // already a DER SubjectPublicKeyInfo
            tlv(0xA3, extensions),
        )
        val signature = Signature.getInstance("SHA256withRSA").run {
            initSign(keyPair.private)
            update(tbs)
            sign()
        }
        val der = seq(tbs, sha256WithRsa, bitString(signature))
        val cert = CertificateFactory.getInstance("X.509").generateCertificate(der.inputStream()) as X509Certificate
        return keyPair to cert
    }

    private val IPV4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")

    // ---- DER ------------------------------------------------------------------------

    private fun tlv(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(tag)
        val n = content.size
        when {
            n < 0x80 -> out.write(n)
            n < 0x100 -> { out.write(0x81); out.write(n) }
            n < 0x10000 -> { out.write(0x82); out.write(n shr 8); out.write(n and 0xFF) }
            else -> { out.write(0x83); out.write(n shr 16); out.write((n shr 8) and 0xFF); out.write(n and 0xFF) }
        }
        out.write(content)
        return out.toByteArray()
    }

    private fun concat(parts: Array<out ByteArray>) = ByteArrayOutputStream().apply { parts.forEach { write(it) } }.toByteArray()
    private fun seq(vararg parts: ByteArray) = tlv(0x30, concat(parts))
    private fun set(vararg parts: ByteArray) = tlv(0x31, concat(parts))
    private fun integer(v: BigInteger) = tlv(0x02, v.toByteArray())
    private fun bool(v: Boolean) = tlv(0x01, byteArrayOf(if (v) 0xFF.toByte() else 0))
    private fun utf8(s: String) = tlv(0x0C, s.toByteArray(Charsets.UTF_8))
    private fun octets(content: ByteArray) = tlv(0x04, content)
    private fun bitString(content: ByteArray) = tlv(0x03, byteArrayOf(0) + content)

    private fun oid(dotted: String): ByteArray {
        val arcs = dotted.split('.').map { it.toLong() }
        val out = ByteArrayOutputStream()
        fun base128(v: Long) {
            val bytes = ArrayList<Int>()
            var x = v
            do { bytes.add(0, (x and 0x7F).toInt()); x = x shr 7 } while (x > 0)
            bytes.forEachIndexed { i, b -> out.write(if (i < bytes.size - 1) b or 0x80 else b) }
        }
        base128(arcs[0] * 40 + arcs[1])
        arcs.drop(2).forEach(::base128)
        return tlv(0x06, out.toByteArray())
    }

    private val UTC_TIME = DateTimeFormatter.ofPattern("yyMMddHHmmss'Z'").withZone(ZoneOffset.UTC)
    private val GENERALIZED_TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss'Z'").withZone(ZoneOffset.UTC)

    /** UTCTime until 2049, GeneralizedTime after, as RFC 5280 requires. */
    private fun time(t: Instant): ByteArray {
        val year = t.atZone(ZoneOffset.UTC).year
        return if (year < 2050) tlv(0x17, UTC_TIME.format(t).toByteArray()) else tlv(0x18, GENERALIZED_TIME.format(t).toByteArray())
    }
}
