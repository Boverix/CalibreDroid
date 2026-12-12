package net.calibredroid.platform

import android.content.ContentResolver
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.provider.DocumentsContract
import net.calibredroid.local.calibre.CalibreLibraryFolder
import net.calibredroid.local.calibre.LibraryFiles
import net.calibredroid.local.calibre.SqlQuery
import java.io.File
import java.io.IOException
import java.io.InputStream

/**
 * A calibre library folder chosen with the system folder picker (ACTION_OPEN_DOCUMENT_TREE):
 * for example a copy on the phone's storage or an SD card, or a cloud drive's folder.
 *
 * SQLite needs a real file, so metadata.db is first copied to the app's cache.
 */
class TreeCalibreLibrary private constructor(
    private val dbFile: File,
    private val database: SQLiteDatabase,
    override val files: LibraryFiles,
) : CalibreLibraryFolder {

    override val db = SqlQuery { sql ->
        database.rawQuery(sql, null).use { c ->
            val rows = ArrayList<List<String?>>(c.count)
            while (c.moveToNext()) rows += List(c.columnCount) { i -> if (c.isNull(i)) null else c.getString(i) }
            rows
        }
    }

    override fun close() {
        database.close()
        dbFile.delete()
    }

    companion object {
        fun open(context: Context, treeUri: Uri): TreeCalibreLibrary {
            val files = TreeFiles(context.contentResolver, treeUri)
            val db = File(context.cacheDir, "calibre-import-metadata.db")
            val input = files.open("metadata.db")
                ?: throw IOException("This folder is not a calibre library: it has no metadata.db")
            input.use { src -> db.outputStream().use { src.copyTo(it) } }
            val database = try {
                SQLiteDatabase.openDatabase(db.path, null, SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS)
            } catch (e: Exception) {
                db.delete()
                throw IOException("metadata.db could not be opened: ${e.message}", e)
            }
            return TreeCalibreLibrary(db, database, files)
        }
    }
}

/** Finds files in a document tree by their path relative to the tree's root, caching folder listings. */
private class TreeFiles(private val resolver: ContentResolver, private val treeUri: Uri) : LibraryFiles {
    private val rootId = DocumentsContract.getTreeDocumentId(treeUri)
    private val listings = HashMap<String, Map<String, String>>() // folder document id -> name -> document id

    private fun children(folderId: String): Map<String, String> = listings.getOrPut(folderId) {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, folderId)
        val projection = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        resolver.query(uri, projection, null, null, null)?.use { c ->
            buildMap { while (c.moveToNext()) put(c.getString(1), c.getString(0)) }
        } ?: emptyMap()
    }

    @Synchronized
    private fun find(relativePath: String): Uri? {
        var id = rootId
        for (part in relativePath.split('/').filter { it.isNotEmpty() }) {
            id = children(id)[part] ?: return null
        }
        return DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
    }

    override fun open(relativePath: String): InputStream? = find(relativePath)?.let { resolver.openInputStream(it) }
}
