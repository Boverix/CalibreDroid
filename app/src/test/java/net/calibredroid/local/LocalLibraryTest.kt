package net.calibredroid.local

import net.calibredroid.testing.FakeImageTools
import net.calibredroid.testing.TestBooks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.time.Instant

class LocalLibraryTest {
    @get:Rule val tmp = TemporaryFolder()
    private val images = FakeImageTools()
    private var time = Instant.parse("2025-01-01T00:00:00Z")
    private fun newLibrary() = LocalLibrary(tmp.root.resolve("lib"), images) { time.also { time = time.plusSeconds(60) } }
    private val library by lazy { newLibrary() } // after the TemporaryFolder rule has run

    private fun add(name: String, bytes: ByteArray) = library.add(name, bytes.inputStream())

    @Test
    fun addsBookWithMetadataAndCover() {
        val r = add("foundation.epub", TestBooks.epub())
        assertTrue(r is AddResult.Added)
        val book = library.get((r as AddResult.Added).id)!!
        assertEquals("Foundation", book.title)
        assertEquals(listOf("Isaac Asimov"), book.authors)
        assertEquals("2025-01-01T00:00:00Z", book.timestamp)
        assertEquals(setOf("epub"), book.formats.keys)
        val file = library.formatFile(book.id, "epub")!!
        assertEquals("Foundation - Isaac Asimov.epub", file.name)
        assertTrue(file.readBytes().contentEquals(TestBooks.epub()))
        assertTrue(book.hasCover)
        assertNotNull(library.coverFile(book.id))
        // No temporary import files left behind
        assertEquals(listOf("books", "library.json"), library.root.list()!!.sorted())
    }

    @Test
    fun duplicatesAndExtraFormats() {
        val first = add("a.epub", TestBooks.epub()) as AddResult.Added
        assertTrue(add("again.epub", TestBooks.epub()) is AddResult.Duplicate)
        // Same title and author in another format: added to the same book.
        val pdf = add("Foundation - Isaac Asimov.pdf", "%PDF".toByteArray())
        assertEquals(AddResult.AddedFormat("Foundation - Isaac Asimov.pdf", first.id, "pdf"), pdf)
        assertEquals(setOf("epub", "pdf"), library.get(first.id)!!.formats.keys)
        assertEquals(1, library.count())
    }

    @Test
    fun rejectsUnsupportedAndEmptyFiles() {
        assertEquals(AddResult.Failed("notes.exe", "not an e-book format"), add("notes.exe", byteArrayOf(1)))
        assertEquals(AddResult.Failed("empty.epub", "the file is empty"), add("empty.epub", ByteArray(0)))
        assertEquals(0, library.count())
    }

    @Test
    fun persistsAcrossRestarts() {
        add("f.epub", TestBooks.epub())
        add("k.azw3", TestBooks.mobi())
        val reopened = newLibrary()
        assertEquals(listOf("Kindred", "Foundation"), reopened.search("", "timestamp", ascending = false).map { reopened.get(it)!!.title })
        // Ids keep increasing after a restart.
        val r = reopened.add("p.fb2", TestBooks.fb2().inputStream()) as AddResult.Added
        assertEquals(3, r.id)
    }

    @Test
    fun damagedIndexIsKeptNotOverwritten() {
        add("f.epub", TestBooks.epub())
        library.root.resolve("library.json").writeText("{ broken")
        val reopened = newLibrary()
        assertThrows(IOException::class.java) { reopened.all() }
        assertTrue(library.root.list()!!.any { it.startsWith("library.json.damaged-") })
    }

    @Test
    fun editsMetadata() {
        val id = (add("f.epub", TestBooks.epub()) as AddResult.Added).id
        val updated = library.update(id, MetadataEdit(title = " Foundation (1951) ", authors = listOf("Isaac Asimov", " "), series = "", tags = listOf("SF", "SF", "Classic"), rating = 9.0))
        assertEquals("Foundation (1951)", updated.title)
        assertEquals(listOf("Isaac Asimov"), updated.authors)
        assertNull(updated.series)
        assertNull(updated.seriesIndex)
        assertEquals(listOf("SF", "Classic"), updated.tags)
        assertEquals(5.0, updated.rating)
        assertEquals("Gnome Press", updated.publisher) // untouched
        assertTrue(updated.lastModified > updated.timestamp)
        assertEquals(updated, newLibrary().get(id))
    }

    @Test
    fun deletesBookAndFiles() {
        val id = (add("f.epub", TestBooks.epub()) as AddResult.Added).id
        library.thumbnail(id, 60, 80)
        library.delete(id)
        assertNull(library.get(id))
        assertFalse(library.bookDir(id).exists())
        assertTrue(library.root.resolve("thumbs").list()!!.isEmpty())
    }

    @Test
    fun removingLastFormatDeletesBook() {
        val id = (add("f.epub", TestBooks.epub()) as AddResult.Added).id
        add("Foundation - Isaac Asimov.pdf", "%PDF".toByteArray())
        library.removeFormat(id, "epub")
        assertEquals(setOf("pdf"), library.get(id)!!.formats.keys)
        library.removeFormat(id, "pdf")
        assertNull(library.get(id))
    }

    @Test
    fun thumbnailsAreCached() {
        val id = (add("f.epub", TestBooks.epub()) as AddResult.Added).id
        val before = images.conversions
        val t1 = library.thumbnail(id, 60, 80)!!
        val t2 = library.thumbnail(id, 60, 80)!!
        assertEquals(t1, t2)
        assertEquals(before + 1, images.conversions)
    }

    @Test
    fun emitsChanges() = runBlocking {
        val changed = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) { library.changes.first() }
        add("f.epub", TestBooks.epub())
        withTimeout(1_000) { changed.join() }
    }
}
