package net.calibredroid.data

import java.util.Base64

/** Encrypts and decrypts small secrets (Android Keystore in the app, a fake in tests). */
interface SecretCipher {
    fun encrypt(plain: ByteArray): ByteArray

    /** Throws if [sealed] was not made by [encrypt] with this cipher's key, or was changed. */
    fun decrypt(sealed: ByteArray): ByteArray
}

/**
 * How passwords are kept in SharedPreferences: "enc1:" and the Base64 of the encrypted bytes.
 * Values without the prefix were saved by older versions, in plain text: they are still read,
 * and the stores save them again encrypted.
 */
object StoredSecret {
    const val PREFIX = "enc1:"

    /** The value read from a store, and whether it should be saved again (it was plain text). */
    data class Opened(val value: String, val needsResave: Boolean)

    fun seal(plain: String, cipher: SecretCipher): String =
        if (plain.isEmpty()) "" else PREFIX + Base64.getEncoder().encodeToString(cipher.encrypt(plain.toByteArray(Charsets.UTF_8)))

    /**
     * The secret in [stored]. A value that cannot be decrypted (e.g. the Keystore key was
     * lost when the app's data was restored to another phone) reads as empty, so the user is
     * asked for the password again instead of the app failing.
     */
    fun open(stored: String?, cipher: SecretCipher): Opened {
        if (stored.isNullOrEmpty()) return Opened("", needsResave = false)
        if (!stored.startsWith(PREFIX)) return Opened(stored, needsResave = true)
        return try {
            val bytes = Base64.getDecoder().decode(stored.substring(PREFIX.length))
            Opened(String(cipher.decrypt(bytes), Charsets.UTF_8), needsResave = false)
        } catch (e: Exception) {
            Opened("", needsResave = false)
        }
    }
}
