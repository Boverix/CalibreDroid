package net.calibredroid.server

import net.calibredroid.network.CalibreAuth
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Server side of HTTP authentication, following calibre's content server:
 * Digest (MD5, qop=auth) by default, or Basic for clients that only support
 * that (calibre's --auth-mode=basic). Nonces are signed timestamps, so no
 * server state is needed, and expire after [maxNonceAgeMs] (then "stale").
 * After [banAfter] failed logins an address is refused for [banMs].
 */
class ServerAuth(
    private val username: String,
    private val password: String,
    private val basic: Boolean = false,
    private val realm: String = "calibredroid",
    private val maxNonceAgeMs: Long = 60 * 60 * 1000,
    private val banAfter: Int = 5,
    private val banMs: Long = 10 * 60 * 1000,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    sealed interface Result {
        data class Ok(val user: String) : Result
        /** Send 401 with this WWW-Authenticate header. */
        data class Challenge(val header: String) : Result
        data object Banned : Result
        data class BadRequest(val message: String) : Result
    }

    private val secret = ByteArray(32).also { SecureRandom().nextBytes(it) }
    private val failures = HashMap<String, Pair<Int, Long>>() // address -> (count, first failure time)

    /**
     * Checks a request. [path] is the decoded request path (without query), compared with
     * the digest "uri" as calibre does.
     */
    fun check(authorization: String?, method: String, path: String, remoteAddress: String): Result {
        if (isBanned(remoteAddress)) return Result.Banned
        if (authorization.isNullOrBlank()) return challenge(stale = false)
        val scheme = authorization.substringBefore(' ').lowercase()
        val rest = authorization.substringAfter(' ', "").trim()

        if (basic) {
            if (scheme != "basic") return Result.BadRequest("Unsupported authentication method")
            val decoded = try {
                String(Base64.getDecoder().decode(rest), Charsets.UTF_8)
            } catch (e: IllegalArgumentException) {
                return Result.BadRequest("The Basic authorization credentials were not valid base64")
            }
            val user = decoded.substringBefore(':')
            val pass = decoded.substringAfter(':', "")
            if (equal(user, username) && equal(pass, password)) return Result.Ok(user)
            return fail(remoteAddress)
        }

        if (scheme != "digest") return Result.BadRequest("Unsupported authentication method")
        val p = parseParams(rest)
        val nonce = p["nonce"].orEmpty()
        val uri = p["uri"].orEmpty()
        val qop = p["qop"]?.lowercase()
        val algorithm = (p["algorithm"] ?: "MD5").uppercase()
        if (p["username"].isNullOrEmpty() || uri.isEmpty() || nonce.isEmpty() || p["response"].isNullOrEmpty()) {
            return Result.BadRequest("Digest algorithm required fields missing")
        }
        if (algorithm != "MD5" && algorithm != "MD5-SESS") return Result.BadRequest("Unsupported digest algorithm")
        if (qop != null && (qop != "auth" || p["cnonce"] == null || p["nc"] == null)) {
            return Result.BadRequest("Unsupported digest qop")
        }
        // Decoded the same way the HTTP server decodes the request path.
        val uriPath = try { URLDecoder.decode(uri.substringBefore('?'), "UTF-8") } catch (e: IllegalArgumentException) { uri }
        if (uriPath != path) return Result.BadRequest("The uri in the Request Line and the Authorization header do not match")

        val timestamp = nonceTimestamp(nonce) ?: return fail(remoteAddress)
        val expected = CalibreAuth.digestResponse(
            username, password, realm, nonce, method, uri, algorithm, qop, p["nc"], p["cnonce"],
        )
        if (p["username"] != username || p["realm"] != realm || !equal(expected, p["response"]!!)) {
            return fail(remoteAddress)
        }
        // Right password but an old nonce: not a failed login, just ask again.
        if (clock() - timestamp > maxNonceAgeMs) return challenge(stale = true)
        return Result.Ok(username)
    }

    private fun challenge(stale: Boolean): Result.Challenge = Result.Challenge(
        if (basic) "Basic realm=\"$realm\", charset=\"UTF-8\""
        else "Digest realm=\"$realm\", nonce=\"${newNonce()}\", algorithm=\"MD5\", qop=\"auth\"" +
            if (stale) ", stale=\"true\"" else ""
    )

    private fun fail(address: String): Result {
        synchronized(failures) {
            val now = clock()
            val (count, first) = failures[address]?.takeIf { now - it.second < banMs } ?: (0 to now)
            failures[address] = (count + 1) to first
        }
        return challenge(stale = false)
    }

    /**
     * KOReader's sync login: the X-Auth-User header and X-Auth-Key, the MD5 of the
     * password. Failures count towards a ban of [banKey], as in calibre's kosync.py.
     */
    fun checkKoSync(user: String?, key: String?, banKey: String): Boolean {
        val expected = MessageDigest.getInstance("MD5").digest(password.toByteArray())
            .joinToString("") { "%02x".format(it) }
        // Always compare, so the response time does not reveal whether the user exists.
        val ok = equal(expected, key.orEmpty().lowercase()) && user == username
        if (!ok) fail(banKey)
        return ok
    }

    fun isBanned(address: String): Boolean = synchronized(failures) {
        val (count, first) = failures[address] ?: return false
        if (clock() - first >= banMs) { failures.remove(address); return false }
        count >= banAfter
    }

    private fun newNonce(): String {
        val ts = java.lang.Long.toHexString(clock())
        return "$ts:${sign(ts)}"
    }

    /** The nonce's time if we issued it, else null. */
    private fun nonceTimestamp(nonce: String): Long? {
        val ts = nonce.substringBefore(':')
        if (!equal(sign(ts), nonce.substringAfter(':', ""))) return null
        return ts.toLongOrNull(16)
    }

    private fun sign(s: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret, "HmacSHA256"))
        return mac.doFinal("$s:$realm".toByteArray()).joinToString("") { "%02x".format(it) }.take(32)
    }

    private fun equal(a: String, b: String) = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())

    companion object {
        private val PARAM = Regex("""([\w-]+)\s*=\s*(?:"((?:[^"\\]|\\.)*)"|([^,\s]*))""")

        fun parseParams(s: String): Map<String, String> = PARAM.findAll(s).associate { m ->
            m.groupValues[1].lowercase() to (m.groups[2]?.value?.replace(Regex("""\\(.)"""), "$1") ?: m.groupValues[3])
        }
    }
}
