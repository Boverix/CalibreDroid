package net.calibredroid.platform

import android.content.Context
import net.calibredroid.data.SecretCipher
import net.calibredroid.data.StoredSecret
import net.calibredroid.server.ServerConfig

/**
 * Settings of the built-in content server, in app-private SharedPreferences.
 * The password is encrypted with [cipher] (a key in the Android Keystore); see [StoredSecret].
 */
class ShareSettingsStore(context: Context, private val cipher: SecretCipher) {
    private val prefs = context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)

    fun load(): ServerConfig {
        val password = StoredSecret.open(prefs.getString(KEY_PASS, null), cipher)
        // Saved in plain text by an older version: encrypt it now.
        if (password.needsResave) prefs.edit().putString(KEY_PASS, StoredSecret.seal(password.value, cipher)).apply()
        return ServerConfig(
            port = prefs.getInt("port", 8080),
            username = prefs.getString("username", "") ?: "",
            password = password.value,
            basicAuth = prefs.getBoolean("basic_auth", false),
            allowChanges = prefs.getBoolean("allow_changes", false),
            https = prefs.getBoolean("https", false),
        )
    }

    fun save(c: ServerConfig) {
        prefs.edit()
            .putInt("port", c.port)
            .putString("username", c.username)
            .putString(KEY_PASS, StoredSecret.seal(c.password, cipher))
            .putBoolean("basic_auth", c.basicAuth)
            .putBoolean("allow_changes", c.allowChanges)
            .putBoolean("https", c.https)
            .apply()
    }

    internal companion object {
        const val FILE_NAME = "share"
        const val KEY_PASS = "password"
    }
}
