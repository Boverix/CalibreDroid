package net.calibredroid.data

import kotlinx.coroutines.flow.StateFlow

/** Where the library screen gets its books. */
enum class LibrarySource { LOCAL, REMOTE }

data class ServerSettings(
    /** The on-device library by default: the app works standalone. */
    val source: LibrarySource = LibrarySource.LOCAL,
    val url: String = "",
    val username: String = "",
    val password: String = "",
    /** Last library the user chose; null means the server's default library. */
    val libraryId: String? = null,
    /**
     * SHA-256 fingerprint of a self-signed HTTPS certificate the user chose to trust for
     * this server (e.g. another phone sharing over HTTPS); empty for none.
     */
    val certificatePin: String = "",
) {
    /** A remote calibre server has been set up. */
    val isConfigured: Boolean get() = url.isNotBlank()
}

/** Stored server connection. [SettingsStore] persists it; tests use a fake. */
interface SettingsRepository {
    val settings: StateFlow<ServerSettings>
    fun update(transform: (ServerSettings) -> ServerSettings)
}
