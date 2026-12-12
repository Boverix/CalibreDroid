package net.calibredroid.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Stores the server connection in app-private SharedPreferences.
 * The password is kept in app-private storage, which other apps cannot read;
 * it is not separately encrypted.
 */
class SettingsStore(context: Context) : SettingsRepository {
    private val prefs = context.getSharedPreferences("server", Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(read())
    override val settings: StateFlow<ServerSettings> = _settings.asStateFlow()

    private fun read() = ServerSettings(
        source = prefs.getString(KEY_SOURCE, null)?.let { runCatching { LibrarySource.valueOf(it) }.getOrNull() }
            ?: LibrarySource.LOCAL,
        url = prefs.getString(KEY_URL, "") ?: "",
        username = prefs.getString(KEY_USER, "") ?: "",
        password = prefs.getString(KEY_PASS, "") ?: "",
        libraryId = prefs.getString(KEY_LIBRARY, null),
        certificatePin = prefs.getString(KEY_PIN, "") ?: "",
    )

    override fun update(transform: (ServerSettings) -> ServerSettings) {
        val s = transform(_settings.value)
        prefs.edit()
            .putString(KEY_SOURCE, s.source.name)
            .putString(KEY_URL, s.url)
            .putString(KEY_USER, s.username)
            .putString(KEY_PASS, s.password)
            .putString(KEY_LIBRARY, s.libraryId)
            .putString(KEY_PIN, s.certificatePin)
            .apply()
        _settings.value = s
    }

    private companion object {
        const val KEY_SOURCE = "source"
        const val KEY_URL = "url"
        const val KEY_USER = "username"
        const val KEY_PASS = "password"
        const val KEY_LIBRARY = "library_id"
        const val KEY_PIN = "certificate_pin"
    }
}
