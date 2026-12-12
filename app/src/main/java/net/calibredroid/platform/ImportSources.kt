package net.calibredroid.platform

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import net.calibredroid.local.BookFormats
import net.calibredroid.local.ImportSource
import net.calibredroid.local.IncomingUris
import java.io.IOException

/** Whether another app may hand us [uri]: content:// from another app only (see [IncomingUris]). */
fun Context.isAcceptableIncoming(uri: Uri): Boolean = IncomingUris.isAcceptable(uri.scheme, uri.authority, packageName)

/**
 * Turns documents (picked, opened with, or shared to the app) into importable sources.
 * Asks the documents' apps for their names: call it off the main thread.
 */
fun Context.importSources(uris: List<Uri>): List<ImportSource> = uris.distinct().filter { isAcceptableIncoming(it) }.map { uri ->
    val shown = try {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    } catch (e: Exception) {
        null // Some apps share URIs that cannot be queried.
    } ?: uri.lastPathSegment?.substringAfterLast('/') ?: "book"
    val name = BookFormats.importName(shown, contentResolver.getType(uri))
    ImportSource(name) { contentResolver.openInputStream(uri) ?: throw IOException("Cannot open $name") }
}

/**
 * Files this activity was opened with ("Open with") or that were shared to it ("Share"), else
 * empty. Only content:// URIs of other apps are kept: see [IncomingUris].
 */
fun Intent.incomingBookUris(context: Context): List<Uri> = rawIncomingUris().filter { context.isAcceptableIncoming(it) }

private fun Intent.rawIncomingUris(): List<Uri> = when (action) {
    Intent.ACTION_VIEW -> listOfNotNull(data)
    Intent.ACTION_SEND -> listOfNotNull(
        if (Build.VERSION.SDK_INT >= 33) getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        else @Suppress("DEPRECATION") getParcelableExtra(Intent.EXTRA_STREAM),
    )
    Intent.ACTION_SEND_MULTIPLE ->
        (if (Build.VERSION.SDK_INT >= 33) getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
        else @Suppress("DEPRECATION") getParcelableArrayListExtra(Intent.EXTRA_STREAM)).orEmpty()
    else -> emptyList()
}
