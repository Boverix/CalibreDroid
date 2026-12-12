package net.calibredroid.platform

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import net.calibredroid.local.LocalLibrary
import net.calibredroid.server.ServerConfig
import net.calibredroid.server.TlsIdentity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/** The built-in server on the device: NanoHTTPD sockets, and HTTPS with Android's TLS (Conscrypt). */
@RunWith(AndroidJUnit4::class)
class ServerControllerTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val dir = File(context.cacheDir, "server-test-${System.nanoTime()}")
    private val library = LocalLibrary(File(dir, "library"), AndroidImageTools())
    // The app's own settings file and key, so its saved sharing settings are put back after.
    private val settings = ShareSettingsStore(context, KeystoreCipher())
    private val saved = settings.load()
    private val controller = ServerController(context, library, settings)

    @After fun cleanUp() {
        controller.stopServer()
        settings.save(saved) // the app's own sharing settings
        dir.deleteRecursively()
    }

    private fun freePort() = ServerSocket(0).use { it.localPort }

    @Test fun servesOverHttpAndStops() {
        val port = freePort()
        settings.save(ServerConfig(port = port))
        val state = controller.startServer()
        assertTrue(state.running)
        val conn = URL("http://127.0.0.1:$port/ajax/library-info").openConnection() as HttpURLConnection
        assertEquals(200, conn.responseCode)
        assertTrue(conn.inputStream.bufferedReader().readText().contains("library_map"))

        controller.stopServer()
        assertEquals(false, controller.state.value.running)
        val refused = runCatching { (URL("http://127.0.0.1:$port/").openConnection() as HttpURLConnection).responseCode }
        assertTrue(refused.exceptionOrNull() is ConnectException)
    }

    @Test fun servesOverHttpsWithItsCertificate() {
        val port = freePort()
        settings.save(ServerConfig(port = port, https = true))
        val state = controller.startServer()
        assertTrue(state.urls.all { it.startsWith("https://") })

        // Trust whatever the server presents, then check it is the certificate the app shows.
        val trustAll = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val ssl = SSLContext.getInstance("TLS").apply { init(null, arrayOf<TrustManager>(trustAll), null) }
        val conn = URL("https://127.0.0.1:$port/ajax/library-info").openConnection() as HttpsURLConnection
        conn.sslSocketFactory = ssl.socketFactory
        conn.hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
        assertEquals(200, conn.responseCode)
        val cert = conn.serverCertificates.first() as X509Certificate
        assertEquals(state.certificateFingerprint, TlsIdentity.fingerprint(cert))
        conn.disconnect()
    }

    @Test fun reportsAPortInUse() {
        ServerSocket(0).use { taken ->
            settings.save(ServerConfig(port = taken.localPort))
            runCatching { controller.startServer() }
            assertTrue(controller.state.value.error!!.contains("${taken.localPort}"))
        }
    }
}
