package net.calibredroid.local

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IncomingUrisTest {
    private val pkg = "net.calibredroid"

    @Test fun acceptsOtherAppsContentUris() {
        assertTrue(IncomingUris.isAcceptable("content", "com.android.providers.downloads.documents", pkg))
        assertTrue(IncomingUris.isAcceptable("CONTENT", "com.google.android.apps.docs.storage", pkg))
        assertTrue(IncomingUris.isAcceptable("content", "net.calibredroidx.files", pkg)) // another app
    }

    @Test fun refusesFilesAndOwnProviders() {
        assertFalse(IncomingUris.isAcceptable("file", null, pkg))
        assertFalse(IncomingUris.isAcceptable("file", "", pkg))
        assertFalse(IncomingUris.isAcceptable("http", "example.com", pkg))
        assertFalse(IncomingUris.isAcceptable(null, "example.com", pkg))
        assertFalse(IncomingUris.isAcceptable("content", null, pkg))
        assertFalse(IncomingUris.isAcceptable("content", "", pkg))
        assertFalse(IncomingUris.isAcceptable("content", "net.calibredroid.files", pkg))
        assertFalse(IncomingUris.isAcceptable("content", "NET.Calibredroid.Files", pkg))
        assertFalse(IncomingUris.isAcceptable("content", "net.calibredroid", pkg))
        assertFalse(IncomingUris.isAcceptable("content", "x@net.calibredroid.files", pkg))
    }
}
