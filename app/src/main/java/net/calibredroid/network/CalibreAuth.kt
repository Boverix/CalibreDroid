package net.calibredroid.network

import okhttp3.Authenticator
import okhttp3.Challenge
import okhttp3.Credentials
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger

/**
 * HTTP authentication for the calibre Content Server.
 *
 * calibre uses Digest auth over plain HTTP and Basic auth over HTTPS (or when
 * started with `--auth-mode=basic`). It answers a request that carries an
 * Authorization scheme it did not ask for with "400 Unsupported authentication
 * method", so this class never guesses: it waits for the server's 401
 * challenge, answers it, then reuses that challenge pre-emptively so later
 * requests (cover thumbnails especially) do not each cost an extra round trip.
 * When the nonce expires, the server sends a new challenge with stale=true and
 * we answer that one.
 */
class CalibreAuth(
    private val username: String,
    private val password: String,
) : Authenticator, Interceptor {

    private class DigestChallenge(
        val realm: String,
        val nonce: String,
        val opaque: String?,
        val algorithm: String,
        val qopAuth: Boolean,
    )

    @Volatile private var digest: DigestChallenge? = null
    @Volatile private var basic: Boolean = false
    private val nonceCount = AtomicInteger(0)
    private val random = SecureRandom()

    private val enabled get() = username.isNotEmpty()

    // Pre-emptive authorization once a challenge has been seen.
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (!enabled || request.header(AUTHORIZATION) != null) return chain.proceed(request)
        val header = when {
            digest != null -> digestHeader(digest!!, request)
            basic -> Credentials.basic(username, password, Charsets.UTF_8)
            else -> null
        }
        return chain.proceed(
            if (header == null) request else request.newBuilder().header(AUTHORIZATION, header).build()
        )
    }

    // Called by OkHttp on a 401.
    override fun authenticate(route: Route?, response: Response): Request? {
        if (!enabled) return null
        // We already answered one challenge for this request and it still failed:
        // the credentials are wrong. Stop instead of looping (and getting banned).
        if (response.priorResponse != null) return null

        val challenges = response.challenges()
        val digestChallenge = challenges.firstOrNull { it.scheme.equals("Digest", ignoreCase = true) }
        val basicChallenge = challenges.firstOrNull { it.scheme.equals("Basic", ignoreCase = true) }

        val header = when {
            digestChallenge != null -> {
                val parsed = parseDigest(digestChallenge) ?: return null
                digest = parsed
                basic = false
                nonceCount.set(0)
                digestHeader(parsed, response.request)
            }
            basicChallenge != null -> {
                basic = true
                digest = null
                Credentials.basic(username, password, Charsets.UTF_8)
            }
            else -> return null
        }
        return response.request.newBuilder().header(AUTHORIZATION, header).build()
    }

    private fun parseDigest(c: Challenge): DigestChallenge? {
        val p = c.authParams
        val nonce = p["nonce"] ?: return null
        val algorithm = (p["algorithm"] ?: "MD5").uppercase()
        if (algorithm != "MD5" && algorithm != "MD5-SESS") return null
        val qops = p["qop"]?.split(',')?.map { it.trim().lowercase() } ?: emptyList()
        return DigestChallenge(
            realm = c.realm ?: p["realm"] ?: "",
            nonce = nonce,
            opaque = p["opaque"],
            algorithm = algorithm,
            qopAuth = "auth" in qops,
        )
    }

    private fun digestHeader(c: DigestChallenge, request: Request): String {
        val url = request.url
        val uri = url.encodedPath + (url.encodedQuery?.let { "?$it" } ?: "")
        val cnonce = if (c.qopAuth) newCnonce() else null
        val nc = if (c.qopAuth) "%08x".format(nonceCount.incrementAndGet()) else null
        val response = digestResponse(
            username, password, c.realm, c.nonce, request.method, uri, c.algorithm,
            qop = if (c.qopAuth) "auth" else null, nc = nc, cnonce = cnonce,
        )
        return buildString {
            append("Digest ")
            append("username=\"").append(quote(username)).append("\", ")
            append("realm=\"").append(quote(c.realm)).append("\", ")
            append("nonce=\"").append(quote(c.nonce)).append("\", ")
            append("uri=\"").append(quote(uri)).append("\", ")
            append("algorithm=").append(if (c.algorithm == "MD5-SESS") "MD5-sess" else "MD5").append(", ")
            append("response=\"").append(response).append("\"")
            if (c.qopAuth) {
                append(", qop=auth, nc=").append(nc)
                append(", cnonce=\"").append(cnonce).append("\"")
            }
            c.opaque?.let { append(", opaque=\"").append(quote(it)).append("\"") }
        }
    }

    private fun newCnonce(): String {
        val bytes = ByteArray(8)
        random.nextBytes(bytes)
        return bytes.toHex()
    }

    companion object {
        private const val AUTHORIZATION = "Authorization"

        private fun quote(s: String) = s.replace("\\", "\\\\").replace("\"", "\\\"")

        private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }

        private fun md5(s: String): String =
            MessageDigest.getInstance("MD5").digest(s.toByteArray(Charsets.UTF_8)).toHex()

        /** RFC 2617 digest computation, exposed for unit tests. */
        fun digestResponse(
            username: String,
            password: String,
            realm: String,
            nonce: String,
            method: String,
            uri: String,
            algorithm: String = "MD5",
            qop: String? = null,
            nc: String? = null,
            cnonce: String? = null,
        ): String {
            var ha1 = md5("$username:$realm:$password")
            if (algorithm.equals("MD5-SESS", ignoreCase = true)) ha1 = md5("$ha1:$nonce:$cnonce")
            val ha2 = md5("$method:$uri")
            return if (qop != null) md5("$ha1:$nonce:$nc:$cnonce:$qop:$ha2") else md5("$ha1:$nonce:$ha2")
        }
    }
}
