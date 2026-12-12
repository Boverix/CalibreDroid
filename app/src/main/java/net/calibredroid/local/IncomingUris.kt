package net.calibredroid.local

/**
 * Which documents other apps may hand to Calibredroid ("Open with", "Share", the file picker).
 *
 * Only content:// URIs, which the sending app grants access to, are accepted. A file:// URI
 * would be opened with this app's own permissions, so another app could make it import (and
 * then share on the network) a private file such as the TLS key or the settings. URIs from
 * this app's own providers are refused for the same reason.
 */
object IncomingUris {
    fun isAcceptable(scheme: String?, authority: String?, ownPackage: String): Boolean {
        if (!scheme.equals("content", ignoreCase = true)) return false
        val a = authority?.lowercase() ?: return false
        if (a.isEmpty()) return false
        val own = ownPackage.lowercase()
        // e.g. net.calibredroid.files (the FileProvider); also a user-info trick like "x@net.calibredroid.files".
        val host = a.substringAfterLast('@')
        return host != own && !host.startsWith("$own.")
    }
}
