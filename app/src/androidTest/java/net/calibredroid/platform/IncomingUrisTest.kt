package net.calibredroid.platform

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** Only other apps' content:// documents are taken from "Open with" and "Share" intents. */
@RunWith(AndroidJUnit4::class)
class IncomingUrisTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val shared = Uri.parse("content://com.android.providers.downloads.documents/document/42")
    private val file = Uri.parse("file:///data/data/${context.packageName}/files/tls/key.der")
    private val own = Uri.parse("content://${context.packageName}.files/library/books/1/book.epub")

    @Test fun openWith() {
        assertEquals(listOf(shared), Intent(Intent.ACTION_VIEW, shared).incomingBookUris(context))
        assertEquals(emptyList<Uri>(), Intent(Intent.ACTION_VIEW, file).incomingBookUris(context))
        assertEquals(emptyList<Uri>(), Intent(Intent.ACTION_VIEW, own).incomingBookUris(context))
    }

    @Test fun shareOneAndMany() {
        val one = Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, file)
        assertEquals(emptyList<Uri>(), one.incomingBookUris(context))
        val many = Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(shared, file, own))
        assertEquals(listOf(shared), many.incomingBookUris(context))
    }

    @Test fun otherIntentsBringNothing() {
        assertEquals(emptyList<Uri>(), Intent(Intent.ACTION_MAIN).incomingBookUris(context))
    }

    @Test fun importSourcesSkipsRefusedUris() {
        assertEquals(emptyList<Any>(), context.importSources(listOf(file, own)))
    }
}
