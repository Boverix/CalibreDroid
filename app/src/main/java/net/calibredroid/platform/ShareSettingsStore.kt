package net.calibredroid.platform

import android.content.Context
import net.calibredroid.server.ServerConfig

/** Settings of the built-in content server, in app-private SharedPreferences. */
class ShareSettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("share", Context.MODE_PRIVATE)

    fun load() = ServerConfig(
        port = prefs.getInt("port", 8080),
        username = prefs.getString("username", "") ?: "",
        password = prefs.getString("password", "") ?: "",
        basicAuth = prefs.getBoolean("basic_auth", false),
        allowChanges = prefs.getBoolean("allow_changes", false),
        https = prefs.getBoolean("https", false),
    )

    fun save(c: ServerConfig) {
        prefs.edit()
            .putInt("port", c.port)
            .putString("username", c.username)
            .putString("password", c.password)
            .putBoolean("basic_auth", c.basicAuth)
            .putBoolean("allow_changes", c.allowChanges)
            .putBoolean("https", c.https)
            .apply()
    }
}
