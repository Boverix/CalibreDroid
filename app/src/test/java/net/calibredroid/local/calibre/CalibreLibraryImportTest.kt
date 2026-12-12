package net.calibredroid.local.calibre

import kotlinx.coroutines.test.runTest
import net.calibredroid.local.AddResult
import net.calibredroid.local.CategoryField
import net.calibredroid.local.LocalLibrary
import net.calibredroid.testing.FakeImageTools
import net.calibredroid.testing.TestBooks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.sql.Connection
import java.sql.DriverManager

/** Imports a calibre library folder built with calibre's own metadata.db schema (standard tables). */
class CalibreLibraryImportTest {
    @get:Rule val tmp = TemporaryFolder()

    private val calibreDir by lazy { tmp.newFolder("Calibre Library") }
    private val library by lazy { LocalLibrary(tmp.root.resolve("phone"), FakeImageTools()) }

    private fun createDb(): Connection {
        val c = DriverManager.getConnection("jdbc:sqlite:" + File(calibreDir, "metadata.db").path)
        c.createStatement().use { st ->
            listOf(
                "CREATE TABLE books (id INTEGER PRIMARY KEY, title TEXT NOT NULL DEFAULT 'Unknown' COLLATE NOCASE, sort TEXT, timestamp TIMESTAMP, pubdate TIMESTAMP, series_index REAL NOT NULL DEFAULT 1.0, author_sort TEXT, isbn TEXT DEFAULT '', lccn TEXT DEFAULT '', path TEXT NOT NULL DEFAULT '', flags INTEGER NOT NULL DEFAULT 1, uuid TEXT, has_cover BOOL DEFAULT 0, last_modified TIMESTAMP)",
                "CREATE TABLE authors (id INTEGER PRIMARY KEY, name TEXT NOT NULL COLLATE NOCASE, sort TEXT, link TEXT NOT NULL DEFAULT '')",
                "CREATE TABLE books_authors_link (id INTEGER PRIMARY KEY, book INTEGER NOT NULL, author INTEGER NOT NULL)",
                "CREATE TABLE series (id INTEGER PRIMARY KEY, name TEXT NOT NULL COLLATE NOCASE, sort TEXT)",
                "CREATE TABLE books_series_link (id INTEGER PRIMARY KEY, book INTEGER NOT NULL, series INTEGER NOT NULL)",
                "CREATE TABLE tags (id INTEGER PRIMARY KEY, name TEXT NOT NULL COLLATE NOCASE)",
                "CREATE TABLE books_tags_link (id INTEGER PRIMARY KEY, book INTEGER NOT NULL, tag INTEGER NOT NULL)",
                "CREATE TABLE publishers (id INTEGER PRIMARY KEY, name TEXT NOT NULL COLLATE NOCASE, sort TEXT)",
                "CREATE TABLE books_publishers_link (id INTEGER PRIMARY KEY, book INTEGER NOT NULL, publisher INTEGER NOT NULL)",
                "CREATE TABLE languages (id INTEGER PRIMARY KEY, lang_code TEXT NOT NULL COLLATE NOCASE)",
                "CREATE TABLE books_languages_link (id INTEGER PRIMARY KEY, book INTEGER NOT NULL, lang_code INTEGER NOT NULL, item_order INTEGER NOT NULL DEFAULT 0)",
                "CREATE TABLE ratings (id INTEGER PRIMARY KEY, rating INTEGER CHECK(rating > -1 AND rating < 11))",
                "CREATE TABLE books_ratings_link (id INTEGER PRIMARY KEY, book INTEGER NOT NULL, rating INTEGER NOT NULL)",
                "CREATE TABLE comments (id INTEGER PRIMARY KEY, book INTEGER NOT NULL, text TEXT NOT NULL COLLATE NOCASE)",
                "CREATE TABLE identifiers (id INTEGER PRIMARY KEY, book INTEGER NOT NULL, type TEXT NOT NULL DEFAULT 'isbn' COLLATE NOCASE, val TEXT NOT NULL COLLATE NOCASE)",
                "CREATE TABLE data (id INTEGER PRIMARY KEY, book INTEGER NOT NULL, format TEXT NOT NULL COLLATE NOCASE, uncompressed_size INTEGER NOT NULL, name TEXT NOT NULL)",
                "CREATE TABLE preferences (id INTEGER PRIMARY KEY, key TEXT NOT NULL, val TEXT NOT NULL, UNIQUE(key))",
                "INSERT INTO preferences (key, val) VALUES ('virtual_libraries', '{\"SF\": \"tags:\\\"=Science Fiction\\\"\", \"Broken\": \"(tags:x\", \"Empty\": \"\"}')",
            ).forEach { st.execute(it) }
        }
        return c
    }

    private fun Connection.exec(sql: String) = createStatement().use { it.execute(sql) }

    private fun file(path: String, bytes: ByteArray) = File(calibreDir, path).apply { parentFile?.mkdirs(); writeBytes(bytes) }

    /** Two books as calibre would store them, plus one whose file is missing. */
    private fun buildLibrary() {
        createDb().use { c ->
            c.exec("""INSERT INTO books (id, title, timestamp, pubdate, series_index, path, uuid, has_cover) VALUES
                (1, 'The Left Hand of Darkness', '2021-03-04 05:06:07.123456+00:00', '1969-03-01 00:00:00+00:00', 4.0, 'Ursula K. Le Guin/The Left Hand of Darkness (1)', 'uuid-1', 1),
                (2, 'Kindred', '2022-01-02 03:04:05+00:00', '0101-01-01 00:00:00+00:00', 1.0, 'Octavia E. Butler/Kindred (2)', 'uuid-2', 0),
                (3, 'Lost', '2022-01-02 03:04:05+00:00', NULL, 1.0, 'Nobody/Lost (3)', 'uuid-3', 0)""")
            c.exec("INSERT INTO authors (id, name) VALUES (1, 'Ursula K. Le Guin'), (2, 'Octavia E. Butler'), (3, 'Nobody')")
            c.exec("INSERT INTO books_authors_link (book, author) VALUES (1, 1), (2, 2), (3, 3)")
            c.exec("INSERT INTO series (id, name) VALUES (1, 'Hainish Cycle')")
            c.exec("INSERT INTO books_series_link (book, series) VALUES (1, 1)")
            c.exec("INSERT INTO tags (id, name) VALUES (1, 'Science Fiction'), (2, 'Classics')")
            c.exec("INSERT INTO books_tags_link (book, tag) VALUES (1, 1), (1, 2), (2, 1)")
            c.exec("INSERT INTO publishers (id, name) VALUES (1, 'Ace Books')")
            c.exec("INSERT INTO books_publishers_link (book, publisher) VALUES (1, 1)")
            c.exec("INSERT INTO languages (id, lang_code) VALUES (1, 'eng')")
            c.exec("INSERT INTO books_languages_link (book, lang_code) VALUES (1, 1), (2, 1)")
            c.exec("INSERT INTO ratings (id, rating) VALUES (1, 8)")
            c.exec("INSERT INTO books_ratings_link (book, rating) VALUES (1, 1)")
            c.exec("INSERT INTO comments (book, text) VALUES (1, '<p>Genly Ai on Gethen.</p>')")
            c.exec("INSERT INTO identifiers (book, type, val) VALUES (1, 'isbn', '9780441478125'), (1, 'goodreads', '18423')")
            c.exec("""INSERT INTO data (book, format, uncompressed_size, name) VALUES
                (1, 'EPUB', 10, 'The Left Hand of Darkness - Ursula K. Le Guin'),
                (1, 'AZW3', 10, 'The Left Hand of Darkness - Ursula K. Le Guin'),
                (2, 'EPUB', 10, 'Kindred - Octavia E. Butler'),
                (3, 'EPUB', 10, 'Lost - Nobody')""")
        }
        file("Ursula K. Le Guin/The Left Hand of Darkness (1)/The Left Hand of Darkness - Ursula K. Le Guin.epub", TestBooks.epub(title = "Other title in file"))
        file("Ursula K. Le Guin/The Left Hand of Darkness (1)/The Left Hand of Darkness - Ursula K. Le Guin.azw3", TestBooks.mobi())
        file("Ursula K. Le Guin/The Left Hand of Darkness (1)/cover.jpg", TestBooks.JPEG)
        file("Octavia E. Butler/Kindred (2)/Kindred - Octavia E. Butler.epub", TestBooks.epub(title = "Kindred"))
    }

    /** A CalibreLibraryFolder over plain files and JDBC, as Android's version is over SAF and SQLiteDatabase. */
    private fun folder() = object : CalibreLibraryFolder {
        val conn: Connection = DriverManager.getConnection("jdbc:sqlite:" + File(calibreDir, "metadata.db").path)
        override val db = SqlQuery { sql ->
            conn.createStatement().use { st ->
                st.executeQuery(sql).use { rs ->
                    val n = rs.metaData.columnCount
                    buildList { while (rs.next()) add(List(n) { i -> rs.getString(i + 1) }) }
                }
            }
        }
        override val files = LibraryFiles { path -> File(calibreDir, path).takeIf { it.isFile }?.inputStream() }
        override fun close() = conn.close()
    }

    @Test
    fun readsCalibreMetadata() {
        buildLibrary()
        val books = folder().use { CalibreMetadataDb.read(it.db) }
        val b = books.first { it.id == 1 }
        assertEquals("The Left Hand of Darkness", b.title)
        assertEquals(listOf("Ursula K. Le Guin"), b.authors)
        assertEquals("Hainish Cycle", b.series)
        assertEquals(4.0, b.seriesIndex)
        assertEquals(listOf("Classics", "Science Fiction"), b.tags)
        assertEquals(4.0, b.rating) // calibre's 8 of 10
        assertEquals("1969-03-01T00:00:00Z", b.pubdate)
        assertEquals("2021-03-04T05:06:07.123456Z", b.timestamp)
        assertEquals(mapOf("isbn" to "9780441478125", "goodreads" to "18423"), b.identifiers)
        assertEquals(setOf("epub", "azw3"), b.formats.keys)
        assertNull(books.first { it.id == 2 }.pubdate) // calibre's "undefined" date
        assertNull(books.first { it.id == 2 }.series)
    }

    @Test
    fun importsBooksWithCalibresMetadataAndCovers() = runTest {
        buildLibrary()
        val progress = mutableListOf<Pair<Int, Int>>()
        val importer = LocalCalibreLibraryImporter(library, io = kotlinx.coroutines.Dispatchers.Unconfined)
        val summary = importer.import(::folder) { done, total -> progress += done to total }

        assertEquals(2, summary.added)
        assertEquals(listOf("Lost: book files are missing"), summary.failed.map { "${it.name}: ${it.reason}" })
        assertEquals(0 to 3, progress.first())
        assertEquals(3 to 3, progress.last())

        val leGuin = library.get(library.search("title:\"=The Left Hand of Darkness\"").single())!!
        // calibre's metadata wins over what is inside the files.
        assertEquals(listOf("Ursula K. Le Guin"), leGuin.authors)
        assertEquals(setOf("epub", "azw3"), leGuin.formats.keys)
        assertEquals("uuid-1", leGuin.uuid)
        assertEquals("2021-03-04T05:06:07.123456Z", leGuin.timestamp)
        assertEquals("Ace Books", leGuin.publisher)
        assertEquals(4.0, leGuin.rating)
        assertTrue(leGuin.hasCover)
        assertEquals(listOf("eng"), leGuin.languages)
        assertEquals(listOf("Science Fiction" to 2, "Classics" to 1), library.categories(CategoryField.TAGS, "popularity", false).map { it.name to it.count })

        // calibre's virtual libraries come along, except searches that cannot work here.
        assertEquals(mapOf("SF" to "tags:\"=Science Fiction\""), library.virtualLibraries())
        assertEquals(2, library.count("SF"))

        // Importing again adds nothing.
        val again = importer.import(::folder) { _, _ -> }
        assertEquals(2, again.duplicates)
        assertEquals(2, library.count())
    }

    @Test
    fun notACalibreLibrary() = runTest {
        File(calibreDir, "metadata.db").writeText("not a database")
        val importer = LocalCalibreLibraryImporter(library, io = kotlinx.coroutines.Dispatchers.Unconfined)
        val e = runCatching { importer.import(::folder) { _, _ -> } }.exceptionOrNull()
        assertTrue(e?.message.orEmpty(), e?.message.orEmpty().contains("metadata.db could not be read"))
        assertEquals(0, library.count())
    }

    @Test
    fun addBookMergesFormatsIntoAnExistingBook() {
        library.add("f.epub", TestBooks.epub().inputStream())
        val r = library.addBook(
            "Foundation",
            net.calibredroid.local.metadata.ExtractedMetadata(title = "Foundation", authors = listOf("Isaac Asimov")),
            listOf(
                LocalLibrary.IncomingFormat("epub") { TestBooks.epub().inputStream() },
                LocalLibrary.IncomingFormat("azw3") { TestBooks.mobi().inputStream() },
            ),
        )
        assertTrue(r.toString(), r is AddResult.AddedFormat)
        assertEquals(setOf("epub", "azw3"), library.get(1)!!.formats.keys)
    }
}
