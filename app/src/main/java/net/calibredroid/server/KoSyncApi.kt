package net.calibredroid.server

import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.IHTTPSession
import fi.iki.elonen.NanoHTTPD.Method
import fi.iki.elonen.NanoHTTPD.Response
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import net.calibredroid.data.CalibreJson

/**
 * KOReader's progress sync protocol under /kosync, as calibre implements it
 * (src/calibre/srv/kosync.py), so KOReader devices can sync their reading position
 * through the phone: Tools → Progress sync → Custom sync server → http://<phone>:8080/kosync
 *
 * Logins use KOReader's X-Auth-User and X-Auth-Key (MD5 of the password) headers and the
 * server's username and password. Accounts cannot be created from KOReader. Without a
 * login on the server any username works, and positions are kept per username.
 * Storing positions needs [ServerConfig.allowChanges], like any change to the library.
 */
internal class KoSyncApi(
    private val store: KoSyncStore,
    private val auth: ServerAuth?,
    private val config: ServerConfig,
    private val clock: () -> Long = { System.currentTimeMillis() / 1000 },
) {
    private class Error(val status: Int, val code: Int, val message: String)

    private val unauthorized = Error(401, 2001, "Unauthorized")
    private val tooMany = Error(403, 2001, "Too many login attempts, try again later")
    private val invalid = Error(403, 2003, "Invalid request")
    private val documentMissing = Error(403, 2004, "Field 'document' not provided.")
    private val registrationDisabled = Error(402, 2005, "User registration is disabled. Log in with the username and password set in Calibredroid's sharing settings.")
    private val documentNotServable = Error(403, 2007, "Field 'document' contains characters the read route cannot serve.")
    private val readOnly = Error(403, 2001, "Syncing reading positions is turned off in Calibredroid's sharing settings")

    private val documentPattern = Regex("[A-Za-z0-9_]+")

    fun handle(s: IHTTPSession): Response {
        val parts = s.uri.trim('/').split('/').filter { it.isNotEmpty() }.drop(1)
        return when (parts.firstOrNull()) {
            "healthcheck" -> ok(buildJsonObject { put("state", "OK") })
            "users" -> when (parts.getOrNull(1)) {
                "create" -> if (s.method == Method.POST) error(registrationDisabled) else methodNotAllowed()
                "auth" -> user(s).fold({ error(it) }, { ok(buildJsonObject { put("authorized", "OK") }) })
                else -> notFound()
            }
            "syncs" -> if (parts.getOrNull(1) == "progress") {
                user(s).fold({ error(it) }) { user ->
                    when (s.method) {
                        Method.PUT -> update(s, user)
                        Method.GET, Method.HEAD -> get(parts.getOrNull(2).orEmpty(), user)
                        else -> methodNotAllowed()
                    }
                }
            } else notFound()
            else -> notFound()
        }
    }

    /** The user (store key) or the error to send. */
    private fun user(s: IHTTPSession): Either {
        val user = s.headers["x-auth-user"].orEmpty()
        val key = s.headers["x-auth-key"].orEmpty()
        val address = s.remoteIpAddress.orEmpty()
        if (auth == null) {
            // No login on the server: it is open to everyone anyway.
            if (user.isEmpty() || key.isEmpty() || ':' in user) return Either.Left(unauthorized)
            return Either.Right("anonymous:$user")
        }
        val banKey = "kosync:$address"
        if (auth.isBanned(address) || auth.isBanned(banKey)) return Either.Left(tooMany)
        if (user.isEmpty() || key.isEmpty() || ':' in user || !auth.checkKoSync(user, key, banKey)) return Either.Left(unauthorized)
        return Either.Right(user)
    }

    private fun update(s: IHTTPSession, user: String): Response {
        if (!config.allowChanges) return error(readOnly)
        val length = s.headers["content-length"]?.toLongOrNull()
        if (length == null || length > 64 * 1024) return error(invalid)
        val data = try {
            BodyStream(s.inputStream, length).use { CalibreJson.parseToJsonElement(it.readBytes().toString(Charsets.UTF_8)) } as? JsonObject
        } catch (e: SerializationException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        } ?: return error(invalid)

        fun str(name: String) = (data[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val document = str("document")
        if (document.isNullOrEmpty() || ':' in document) return error(documentMissing)
        if (!documentPattern.matches(document)) return error(documentNotServable)
        if (document.length > MAX_FIELD) return error(invalid)
        // KOReader sends page numbers for PDFs as numbers and XPointers as strings.
        val progressValue = data["progress"] as? JsonPrimitive
        val progress = when {
            progressValue == null -> null
            progressValue.isString -> progressValue.content
            progressValue.longOrNull != null -> progressValue.content
            progressValue.doubleOrNull != null -> progressValue.content
            else -> null
        }
        val percentage = (data["percentage"] as? JsonPrimitive)?.let { if (it.isString) it.content.toDoubleOrNull() else it.doubleOrNull }
        val device = str("device")
        val deviceId = data["device_id"]?.takeIf { it !is JsonNull }?.let { if (it is JsonPrimitive && it.isString) it.content else "" }
        if (percentage == null || percentage.isNaN() || percentage !in 0.0..1.0) return error(invalid)
        if (!valid(progress) || !valid(device) || (deviceId != null && !valid(deviceId))) return error(invalid)

        val timestamp = clock()
        store.put(user, KoSyncProgress(document, progress!!, percentage, device!!, deviceId, timestamp))
        return ok(buildJsonObject { put("document", document); put("timestamp", timestamp) })
    }

    private fun get(document: String, user: String): Response {
        if (document.isEmpty() || ':' in document) return error(documentMissing)
        val p = store.get(user, document) ?: return ok(JsonObject(emptyMap()))
        return ok(buildJsonObject {
            put("document", p.document)
            put("progress", p.progress)
            put("percentage", p.percentage)
            put("device", p.device)
            put("timestamp", p.timestamp)
            if (p.deviceId != null) put("device_id", p.deviceId)
        })
    }

    private fun valid(s: String?) = s != null && s.isNotEmpty() && s.length <= MAX_FIELD

    private fun ok(o: JsonObject) = json(Response.Status.OK.requestStatus, "OK", o)

    private fun error(e: Error) = json(e.status, reason(e.status), buildJsonObject { put("code", e.code); put("message", e.message) })

    private fun methodNotAllowed() = json(405, "Method Not Allowed", buildJsonObject { put("message", "Method not allowed") })
    private fun notFound() = json(404, "Not Found", buildJsonObject { put("message", "Not found") })

    private fun reason(status: Int) = when (status) {
        401 -> "Unauthorized"
        402 -> "Payment Required"
        403 -> "Forbidden"
        else -> "Error"
    }

    private fun json(status: Int, reason: String, body: JsonObject): Response {
        val st = object : Response.IStatus {
            override fun getDescription() = "$status $reason"
            override fun getRequestStatus() = status
        }
        return NanoHTTPD.newFixedLengthResponse(st, "application/json; charset=UTF-8", body.toString())
            .apply { addHeader("Cache-Control", "no-cache") }
    }

    private sealed interface Either {
        data class Left(val error: Error) : Either
        data class Right(val user: String) : Either
    }

    private inline fun <T> Either.fold(onError: (Error) -> T, onUser: (String) -> T): T = when (this) {
        is Either.Left -> onError(error)
        is Either.Right -> onUser(user)
    }

    companion object {
        /** KOReader sends MD5 hashes and short XPointers. */
        const val MAX_FIELD = 4096
    }
}
