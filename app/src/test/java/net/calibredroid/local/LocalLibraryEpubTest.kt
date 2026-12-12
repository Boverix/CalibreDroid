package net.calibredroid.local

import net.calibredroid.local.epub.EpubPolisher
import net.calibredroid.local.epub.PolishOptions
import net.calibredroid.local.metadata.EpubReader
import net.calibredroid.testing.FakeImageTools
import net.calibredroid.testing.TestBooks
import net.calibredroid.testing.TestEpubs
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The library writes edits into the books' EPUB files. */
class LocalLibraryEpubTest {
    @get:Rule val tmp = TemporaryFolder()
    private val images = FakeImageTools()
    private val library by lazy { LocalLibrary(tmp.root.resolve("lib"), images) }

    private fun add(bytes: ByteArray = TestBooks.epub(), name: String = "f.epub") =
        (library.add(name, bytes.inputStream()) as AddResult.Added).id

    @Test fun editedDetailsAreWrittenIntoTheEpub() {
        val id = add()
        val before = library.get(id)!!.formats.getValue("epub")
        library.update(id, MetadataEdit(title = "Foundation and Empire", tags = listOf("SF"), seriesIndex = 2.0, languages = listOf("en", "it")))
        val m = EpubReader.read(library.formatFile(id, "epub")!!)
        assertEquals("Foundation and Empire", m.title)
        assertEquals(listOf("SF"), m.tags)
        assertEquals(2.0, m.seriesIndex!!, 0.0)
        assertEquals(listOf("en", "it"), m.languages)
        assertEquals(listOf("en", "it"), library.get(id)!!.languages)
        val after = library.get(id)!!.formats.getValue("epub")
        assertNotEquals(before.mtime + before.size, after.mtime + after.size) // full-text index will re-read it
        assertNull(library.originalFile(id, "epub")) // detail edits keep no copy
    }

    @Test fun coverIsChangedInLibraryAndEpub() {
        val id = add()
        library.thumbnail(id, 10, 10)
        val image = byteArrayOf(9, 8, 7)
        library.setCover(id, image)
        val stored = images.toJpeg(image, 1200, 1600)
        assertArrayEquals(stored, library.coverFile(id)!!.readBytes())
        assertArrayEquals(stored, EpubReader.read(library.formatFile(id, "epub")!!).cover)
        assertTrue(library.thumbnail(id, 10, 10)!!.readBytes().contentEquals(images.toJpeg(stored, 10, 10)))
    }

    @Test fun polishKeepsTheOriginalWhichCanBeRestored() {
        val id = add(TestEpubs.epub3(), "t.epub")
        val original = library.formatFile(id, "epub")!!.readBytes()
        val report = library.editEpub(id, "epub", keepOriginal = true) { EpubPolisher.polish(it, PolishOptions(removeUnusedFiles = true)) }
        assertTrue(report.lines.single().contains("removed 3"))
        assertArrayEquals(original, library.originalFile(id, "epub")!!.readBytes())
        // A second polish keeps the first original.
        library.editEpub(id, "epub", keepOriginal = true) { EpubPolisher.polish(it, PolishOptions(smartenPunctuation = true)) }
        assertArrayEquals(original, library.originalFile(id, "epub")!!.readBytes())

        library.update(id, MetadataEdit(title = "Kept Title"))
        library.restoreOriginal(id, "epub")
        assertNull(library.originalFile(id, "epub"))
        val restored = EpubReader.read(library.formatFile(id, "epub")!!)
        assertEquals("Kept Title", restored.title) // the library's details are written into the restored file
        assertNotNull(library.formatFile(id, "epub"))
    }

    @Test fun onlyEpubFormatsAreEditable() {
        val id = add(TestBooks.fb2(), "p.fb2")
        assertEquals(emptyList<String>(), library.editableFormats(id))
        assertTrue(runCatching { library.editEpub(id, "fb2", false) { } }.isFailure)
        library.update(id, MetadataEdit(title = "Still fine")) // nothing to embed into, no error
        assertEquals("Still fine", library.get(id)!!.title)
    }
}
