package net.calibredroid.local.calibre

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import net.calibredroid.local.AddResult
import net.calibredroid.local.ImportSummary
import net.calibredroid.local.LocalLibrary
import net.calibredroid.local.SearchSyntaxException
import net.calibredroid.data.CalibreJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import net.calibredroid.local.metadata.ExtractedMetadata
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException

/** Runs a read-only query on calibre's metadata.db. Each row is its columns as text (or null). */
fun interface SqlQuery {
    fun rows(sql: String): List<List<String?>>
}

/** Opens a file in the calibre library folder by its relative path ("Author/Title (12)/Title.epub"), or null if missing. */
fun interface LibraryFiles {
    fun open(relativePath: String): InputStream?
}

/** A calibre library folder the user picked: its database and its files. */
interface CalibreLibraryFolder : Closeable {
    val db: SqlQuery
    val files: LibraryFiles
}

/** A book as stored in calibre's metadata.db. */
data class CalibreBook(
    val id: Int,
    val title: String,
    val authors: List<String>,
    val series: String?,
    val seriesIndex: Double?,
    val tags: List<String>,
    val comments: String?,
    val publisher: String?,
    /** ISO-8601, or null when calibre has no date ("undefined", year 101) */
    val pubdate: String?,
    val timestamp: String?,
    val languages: List<String>,
    /** 0..5 (calibre stores 0..10) */
    val rating: Double?,
    val identifiers: Map<String, String>,
    val uuid: String?,
    /** Folder of the book, relative to the library folder */
    val path: String,
    val hasCover: Boolean,
    /** format (lower case) -> file name without extension, from calibre's "data" table */
    val formats: Map<String, String>,
) {
    fun formatPath(format: String) = "$path/${formats.getValue(format)}.$format"
    val coverPath get() = "$path/cover.jpg"
}

/**
 * Reads calibre's library database (metadata.db). Only standard columns are read;
 * custom columns are ignored. Queries avoid sorting on text columns, because calibre's
 * own collations are not available outside calibre.
 */
object CalibreMetadataDb {

    fun read(db: SqlQuery): List<CalibreBook> {
        fun multi(sql: String): Map<Int, List<String>> {
            val out = LinkedHashMap<Int, MutableList<String>>()
            for (row in db.rows(sql)) {
                val book = row[0]?.toIntOrNull() ?: continue
                val value = row[1]?.takeIf { it.isNotBlank() } ?: continue
                out.getOrPut(book) { mutableListOf() } += value
            }
            return out
        }
        fun single(sql: String) = multi(sql).mapValues { it.value.first() }

        val authors = multi("SELECT l.book, a.name FROM books_authors_link l JOIN authors a ON a.id = l.author ORDER BY l.id")
        val series = single("SELECT l.book, s.name FROM books_series_link l JOIN series s ON s.id = l.series")
        val tags = multi("SELECT l.book, t.name FROM books_tags_link l JOIN tags t ON t.id = l.tag")
        val publishers = single("SELECT l.book, p.name FROM books_publishers_link l JOIN publishers p ON p.id = l.publisher")
        val languages = multi("SELECT l.book, g.lang_code FROM books_languages_link l JOIN languages g ON g.id = l.lang_code ORDER BY l.item_order")
        val ratings = single("SELECT l.book, r.rating FROM books_ratings_link l JOIN ratings r ON r.id = l.rating")
        val comments = single("SELECT book, text FROM comments")
        val identifiers = HashMap<Int, MutableMap<String, String>>()
        for (row in db.rows("SELECT book, type, val FROM identifiers")) {
            val book = row[0]?.toIntOrNull() ?: continue
            val type = row[1]?.takeIf { it.isNotBlank() } ?: continue
            val value = row[2]?.takeIf { it.isNotBlank() } ?: continue
            identifiers.getOrPut(book) { mutableMapOf() }[type] = value
        }
        val formats = HashMap<Int, MutableMap<String, String>>()
        for (row in db.rows("SELECT book, format, name FROM data")) {
            val book = row[0]?.toIntOrNull() ?: continue
            val format = row[1]?.lowercase()?.takeIf { it.isNotBlank() } ?: continue
            val name = row[2]?.takeIf { it.isNotBlank() } ?: continue
            formats.getOrPut(book) { mutableMapOf() }[format] = name
        }

        return db.rows("SELECT id, title, timestamp, pubdate, series_index, uuid, has_cover, path FROM books ORDER BY id").mapNotNull { row ->
            val id = row[0]?.toIntOrNull() ?: return@mapNotNull null
            val path = row[7]?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val s = series[id]
            CalibreBook(
                id = id,
                title = row[1]?.takeIf { it.isNotBlank() } ?: "Unknown",
                authors = authors[id].orEmpty(),
                series = s,
                seriesIndex = if (s == null) null else row[4]?.toDoubleOrNull() ?: 1.0,
                tags = tags[id].orEmpty().sortedBy { it.lowercase() },
                comments = comments[id],
                publisher = publishers[id],
                pubdate = date(row[3]),
                timestamp = date(row[2]),
                languages = languages[id].orEmpty(),
                rating = ratings[id]?.toDoubleOrNull()?.div(2)?.takeIf { it > 0 }?.coerceAtMost(5.0),
                identifiers = identifiers[id].orEmpty(),
                uuid = row[5],
                path = path,
                hasCover = row[6] == "1" || row[6].equals("true", ignoreCase = true),
                formats = formats[id].orEmpty(),
            )
        }
    }

    /** calibre's virtual libraries (name -> search), kept as JSON in the preferences table. */
    fun virtualLibraries(db: SqlQuery): Map<String, String> = try {
        val json = db.rows("SELECT val FROM preferences WHERE key = 'virtual_libraries'").firstOrNull()?.firstOrNull()
        if (json == null) emptyMap()
        else (CalibreJson.parseToJsonElement(json) as? JsonObject).orEmpty().mapNotNull { (name, v) ->
            val search = (v as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (name.isBlank() || search.isNullOrBlank()) null else name to search
        }.toMap()
    } catch (e: Exception) {
        emptyMap() // an old library without preferences, or unreadable JSON
    }

    /** calibre stores "2023-05-01 12:00:00.123456+00:00"; year 101 and earlier means "no date". */
    fun date(s: String?): String? {
        if (s.isNullOrBlank()) return null
        return try {
            val d = OffsetDateTime.parse(s.trim().replace(' ', 'T'))
            if (d.year <= 101) null else d.toInstant().toString()
        } catch (e: DateTimeParseException) {
            null
        }
    }
}

fun interface CalibreLibraryImporter {
    /**
     * Imports every book of a calibre library folder, opened with [open] (on a background
     * thread: it may copy the database). [onProgress] gets (books done, total).
     */
    suspend fun import(open: () -> CalibreLibraryFolder, onProgress: (Int, Int) -> Unit): ImportSummary
}

/** Copies the books of a calibre library folder, with their calibre metadata and covers, into [library]. */
class LocalCalibreLibraryImporter(
    private val library: LocalLibrary,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : CalibreLibraryImporter {

    override suspend fun import(open: () -> CalibreLibraryFolder, onProgress: (Int, Int) -> Unit): ImportSummary = withContext(io) {
        open().use { f ->
            val books = try {
                CalibreMetadataDb.read(f.db)
            } catch (e: Exception) {
                throw IOException("This folder's metadata.db could not be read: ${e.message}", e)
            }
            val results = ArrayList<AddResult>(books.size)
            onProgress(0, books.size)
            for ((i, book) in books.withIndex()) {
                ensureActive()
                results += importBook(book, f.files)
                onProgress(i + 1, books.size)
            }
            importVirtualLibraries(f.db)
            ImportSummary(results)
        }
    }

    /**
     * Adds calibre's virtual libraries that the phone library does not have yet. Searches
     * that use what Calibredroid's search does not support (such as custom columns) are skipped.
     */
    private fun importVirtualLibraries(db: SqlQuery) {
        val existing = library.virtualLibraries().keys
        for ((name, search) in CalibreMetadataDb.virtualLibraries(db)) {
            if (name in existing) continue
            try {
                library.setVirtualLibrary(name, search)
            } catch (e: SearchSyntaxException) {
                // not supported here
            } catch (e: IllegalArgumentException) {
                // invalid name
            }
        }
    }

    private fun importBook(book: CalibreBook, files: LibraryFiles): AddResult {
        val name = book.title
        val available = book.formats.keys.filter { fmt ->
            // Probe once so that missing files are reported instead of failing the whole book.
            files.open(book.formatPath(fmt))?.use { true } ?: false
        }
        if (available.isEmpty()) {
            return AddResult.Failed(name, if (book.formats.isEmpty()) "no book files" else "book files are missing")
        }
        val cover = if (book.hasCover) {
            try { files.open(book.coverPath)?.use { it.readBytes() } } catch (e: IOException) { null }
        } else null
        val meta = ExtractedMetadata(
            title = book.title,
            authors = book.authors,
            series = book.series,
            seriesIndex = book.seriesIndex,
            tags = book.tags,
            comments = book.comments,
            publisher = book.publisher,
            pubdate = book.pubdate,
            languages = book.languages,
            rating = book.rating,
            identifiers = book.identifiers,
            cover = cover,
        )
        return library.addBook(
            name = name,
            meta = meta,
            formats = available.map { fmt ->
                LocalLibrary.IncomingFormat(fmt) {
                    files.open(book.formatPath(fmt)) ?: throw IOException("${book.formatPath(fmt)} is missing")
                }
            },
            timestamp = book.timestamp,
            uuid = book.uuid,
        )
    }
}
