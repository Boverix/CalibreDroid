package net.calibredroid

import kotlinx.coroutines.test.runTest
import net.calibredroid.network.CalibreApi
import net.calibredroid.network.CalibreAuth
import net.calibredroid.data.CalibreJson
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.security.MessageDigest

class CalibreAuthTest {

    @Test
    fun rfc2617Vector() {
        // Example from RFC 2617 section 3.5
        val r = CalibreAuth.digestResponse(
            username = "Mufasa", password = "Circle Of Life", realm = "testrealm@host.com",
            nonce = "dcd98b7102dd2f0e8b11d0f600bfb0c093", method = "GET", uri = "/dir/index.html",
            qop = "auth", nc = "00000001", cnonce = "0a4f113b",
        )
        assertEquals("6629fae49393a05397450978507c4ef1", r)
    }

    // ---- A fake server that checks digest auth the way calibre's auth.py does ----

    private lateinit var server: MockWebServer
    private var nonceSeq = 0
    private val issued = mutableSetOf<String>()
    private val seenAuthHeaders = mutableListOf<String?>()

    private fun md5(s: String) =
        MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun parse(h: String): Map<String, String> =
        Regex("""(\w+)=(?:"((?:[^"\\]|\\.)*)"|([^,\s]*))""").findAll(h.removePrefix("Digest "))
            .associate { m -> m.groupValues[1] to (m.groups[2]?.value ?: m.groupValues[3]) }

    private fun challenge(): MockResponse {
        val nonce = "n${++nonceSeq}"
        issued += nonce
        return MockResponse().setResponseCode(401)
            .addHeader("WWW-Authenticate", """Digest realm="calibre", nonce="$nonce", algorithm="MD5", qop="auth"""")
    }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val auth = request.getHeader("Authorization")
                seenAuthHeaders += auth
                if (auth == null) return challenge()
                if (!auth.startsWith("Digest ")) {
                    return MockResponse().setResponseCode(400).setBody("Unsupported authentication method")
                }
                val p = parse(auth)
                val uri = p.getValue("uri")
                if (uri != request.path) return MockResponse().setResponseCode(400)
                val ha1 = md5("kovid:calibre:s3cret")
                val ha2 = md5("${request.method}:$uri")
                val expected = md5("$ha1:${p["nonce"]}:${p["nc"]}:${p["cnonce"]}:${p["qop"]}:$ha2")
                if (p["nonce"] !in issued || p["response"] != expected) return challenge()
                return when (request.requestUrl!!.encodedPath) {
                    "/ajax/library-info" -> MockResponse().setBody(
                        """{"library_map": {"Calibre_Library": "Calibre Library"}, "default_library": "Calibre_Library"}"""
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
    }

    @After
    fun tearDown() = server.shutdown()

    private fun api(user: String, pass: String): CalibreApi {
        val auth = CalibreAuth(user, pass)
        val client = OkHttpClient.Builder().addInterceptor(auth).authenticator(auth).build()
        return Retrofit.Builder().baseUrl(server.url("/")).client(client)
            .addConverterFactory(CalibreJson.asConverterFactory("application/json".toMediaType()))
            .build().create(CalibreApi::class.java)
    }

    @Test
    fun digestLoginThenPreemptive() = runTest {
        val api = api("kovid", "s3cret")
        assertEquals("Calibre_Library", api.libraryInfo().defaultLibrary)
        assertEquals(2, server.requestCount) // challenge + answer
        api.libraryInfo()
        assertEquals(3, server.requestCount) // pre-emptive digest, no extra round trip
        assertNull(seenAuthHeaders[0])
        assertTrue(seenAuthHeaders[2]!!.contains("nc=00000002"))
    }

    @Test
    fun wrongPasswordStopsAfterOneRetry() = runTest {
        val api = api("kovid", "wrong")
        val e = runCatching { api.libraryInfo() }.exceptionOrNull()
        assertTrue(e is HttpException && e.code() == 401)
        assertEquals(2, server.requestCount)
    }
}
