package net.calibredroid.server

import net.calibredroid.local.LocalLibrary
import net.calibredroid.network.CertificatePins
import net.calibredroid.testing.FakeImageTools
import net.calibredroid.testing.TestBooks
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.time.Duration
import java.time.Instant

class HttpsTest {
    @get:Rule val tmp = TemporaryFolder()
    private var server: ContentServer? = null

    @After fun stop() { server?.stop() }

    @Test fun certificateHasAddressesAndValidity() {
        val now = Instant.parse("2026-01-01T00:00:00Z")
        val (_, cert) = SelfSignedCertificate.generate("Calibredroid", listOf("192.168.1.20", "127.0.0.1"), now = now)
        cert.checkValidity(java.util.Date.from(now.plusSeconds(60)))
        cert.verify(cert.publicKey)
        val ips = cert.subjectAlternativeNames.filter { it[0] == 7 }.map { it[1] as String }
        assertTrue(ips.toString(), "192.168.1.20" in ips && "127.0.0.1" in ips)
        assertTrue(cert.subjectAlternativeNames.any { it[0] == 2 && it[1] == "localhost" })
        val days = Duration.between(cert.notBefore.toInstant(), cert.notAfter.toInstant()).toDays()
        assertTrue("$days", days in 824..826)
        assertEquals(-1, cert.basicConstraints)
        assertTrue(cert.extendedKeyUsage.contains("1.3.6.1.5.5.7.3.1"))
    }

    @Test fun storeKeepsAndRenewsTheCertificate() {
        var now = Instant.parse("2026-01-01T00:00:00Z")
        val store = TlsIdentityStore(tmp.root.resolve("tls")) { now }
        val first = store.getOrCreate(listOf("192.168.1.20"))
        assertEquals(first.sha256Fingerprint, TlsIdentityStore(tmp.root.resolve("tls")) { now }.load()!!.sha256Fingerprint)
        assertEquals(first.sha256Fingerprint, store.getOrCreate(listOf("192.168.1.20")).sha256Fingerprint)
        now = now.plus(Duration.ofDays(810)) // under 30 days left
        assertNotEquals(first.sha256Fingerprint, store.getOrCreate(listOf("192.168.1.20")).sha256Fingerprint)
        val renewed = store.load()!!.sha256Fingerprint
        assertNotEquals(renewed, store.regenerate(listOf("10.0.0.2")).sha256Fingerprint)
    }

    @Test fun serverSpeaksHttpsToPinnedClientsOnly() {
        val library = LocalLibrary(tmp.root.resolve("lib"), FakeImageTools())
        library.add("f.epub", TestBooks.epub().inputStream())
        val tls = TlsIdentityStore(tmp.root.resolve("tls")).getOrCreate(listOf("127.0.0.1"))
        val s = ContentServer(library, ServerConfig(port = 0), "127.0.0.1", tls)
        s.start(5_000, true)
        server = s
        val base = "https://127.0.0.1:${s.listeningPort}"

        val fetched = CertificatePins.fetchCertificate("127.0.0.1", s.listeningPort)
        assertEquals(tls.sha256Fingerprint, CertificatePins.fingerprint(fetched))

        try {
            OkHttpClient().newCall(Request.Builder().url("$base/ajax/library-info").build()).execute().close()
            fail("an unpinned client must not trust a self-signed certificate")
        } catch (e: IOException) {
            assertTrue(CertificatePins.isTlsFailure(e))
        }

        val pinned = CertificatePins.apply(OkHttpClient.Builder(), tls.sha256Fingerprint).build()
        pinned.newCall(Request.Builder().url("$base/ajax/library-info").build()).execute().use {
            assertEquals(200, it.code)
            assertTrue(it.body!!.string().contains("library_map"))
        }
        pinned.newCall(Request.Builder().url("$base/opds").build()).execute().use {
            val body = it.body!!.string()
            assertTrue(body, body.contains("https://127.0.0.1:${s.listeningPort}/opds"))
            assertFalse(body.contains("http://127.0.0.1"))
        }
        val wrongPin = CertificatePins.apply(OkHttpClient.Builder(), "00:11").build()
        try {
            wrongPin.newCall(Request.Builder().url("$base/").build()).execute().close()
            fail()
        } catch (e: IOException) {
            assertNotNull(e)
        }
    }
}
