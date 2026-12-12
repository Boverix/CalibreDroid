package net.calibredroid.local.epub

import net.calibredroid.local.metadata.EpubReader
import net.calibredroid.testing.TestBooks
import net.calibredroid.testing.TestEpubs
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

class EpubBookTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun file(bytes: ByteArray) = tmp.newFile("b${System.nanoTime()}.epub").apply { writeBytes(bytes) }

    @Test fun pathsResolveAndRelativize() {
        assertEquals("OEBPS/text/chapter 1.xhtml", EpubPaths.resolve("OEBPS", "text/chapter%201.xhtml"))
        assertEquals("images/a.png", EpubPaths.resolve("OEBPS/text", "../../images/a.png"))
        assertNull(EpubPaths.resolve("OEBPS", "../../escape.png"))
        assertEquals("../images/my%20map.png", EpubPaths.relative("OEBPS/text", "OEBPS/images/my map.png"))
        assertEquals("ch2.xhtml", EpubPaths.relative("OEBPS/text", "OEBPS/text/ch2.xhtml"))
        assertEquals("OEBPS/a.css", EpubPaths.relative("", "OEBPS/a.css"))
        assertEquals("../../x.css", EpubPaths.relative("a/b", "x.css"))
        assertTrue(EpubPaths.isExternal("http://x"))
        assertTrue(EpubPaths.isExternal("mailto:a@b"))
        assertTrue(EpubPaths.isExternal("#frag"))
        assertFalse(EpubPaths.isExternal("text/a.xhtml#frag"))
        assertTrue(EpubPaths.isValidNewPath("OEBPS/text/new.xhtml"))
        assertFalse(EpubPaths.isValidNewPath("../x"))
        assertFalse(EpubPaths.isValidNewPath("a//b"))
        assertFalse(EpubPaths.isValidNewPath("/abs"))
    }

    @Test fun readsManifestSpineAndWritesAValidEpub() {
        val f = file(TestEpubs.epub3())
        val book = EpubBook.open(f)
        assertEquals("OEBPS/content.opf", book.opfPath)
        assertTrue(book.isEpub3)
        assertEquals(listOf("OEBPS/text/chapter 1.xhtml", "OEBPS/text/ch2.xhtml"), book.spine())
        assertEquals("OEBPS/fonts/Serif.ttf", book.manifest().single { it.id == "font" }.path)

        book.putText("OEBPS/text/ch2.xhtml", book.text("OEBPS/text/ch2.xhtml")!!.replace("The end.", "Fin."))
        book.writeTo(f)
        ZipFile(f).use { zip ->
            val first = zip.entries().nextElement()
            assertEquals("mimetype", first.name)
            assertEquals(ZipEntry.STORED, first.method)
            assertEquals("application/epub+zip", zip.getInputStream(first).readBytes().decodeToString())
            assertTrue(zip.getInputStream(zip.getEntry("OEBPS/text/ch2.xhtml")).readBytes().decodeToString().contains("Fin."))
        }
        assertFalse(File(f.parentFile, f.name + ".writing").exists())
    }

    @Test fun movingKeepsOrderAndRefusesUnsafePaths() {
        val book = EpubBook.open(file(TestEpubs.epub3()))
        val before = book.paths.indexOf("OEBPS/images/map.png")
        book.move("OEBPS/images/map.png", "OEBPS/images/world.png")
        assertEquals(before, book.paths.indexOf("OEBPS/images/world.png"))
        assertTrue(runCatching { book.put("../x", byteArrayOf()) }.isFailure)
    }

    @Test fun refusesZipsWithUnsafeNames() {
        val evil = TestBooks.zip("mimetype" to "application/epub+zip".toByteArray(), "../../evil.txt" to byteArrayOf(1))
        assertTrue(runCatching { EpubBook.open(file(evil)) }.exceptionOrNull()!!.message!!.contains("Unsafe"))
    }

    @Test fun xmlRoundTripKeepsNamespacesAndEntities() {
        val doc = XmlText.parse("<!DOCTYPE html><html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\"><p epub:type=\"x\">a&nbsp;b &amp; c &unknown;</p></html>")
        val out = XmlText.write(doc)
        assertTrue(out, out.contains("xmlns:epub=\"http://www.idpf.org/2007/ops\""))
        assertTrue(out, out.contains("a b &amp; c &amp;unknown;"))
        XmlText.parse(out) // still well-formed
        assertEquals("Chapter Two & x", XmlText.plainText("Chapter <i>Two</i> &amp;\n x"))
        assertTrue(XmlText.problem("<a><b></a>") != null)
        assertNull(XmlText.problem("<a/>"))
    }

    @Test fun metadataIsWrittenForEpub2() {
        val f = file(TestBooks.epub())
        val book = EpubBook.open(f)
        EpubMetadataWriter.apply(book, EpubDetails(
            title = "Second Foundation", authors = listOf("Isaac Asimov", "Jane Roe"), series = "Foundation",
            seriesIndex = 3.0, tags = listOf("SF", "Classic"), publisher = null, rating = 4.5,
            comments = "<p>New &amp; improved</p>", languages = listOf("it"),
        ))
        book.writeTo(f)
        val m = EpubReader.read(f)
        assertEquals("Second Foundation", m.title)
        assertEquals(listOf("Isaac Asimov", "Jane Roe"), m.authors)
        assertEquals("Foundation", m.series)
        assertEquals(3.0, m.seriesIndex!!, 0.0)
        assertEquals(listOf("SF", "Classic"), m.tags)
        assertNull(m.publisher)
        assertEquals(4.5, m.rating!!, 0.0)
        assertEquals("<p>New &amp; improved</p>", m.comments)
        assertEquals(listOf("it"), m.languages)
        val opf = EpubBook.open(f).text("OEBPS/content.opf")!!
        assertTrue(opf, opf.contains("Some Illustrator")) // other roles are kept
        assertTrue(opf, opf.contains("opf:file-as=\"Roe, Jane\""))
        assertTrue(opf, opf.contains("9780553293357")) // identifiers untouched
    }

    @Test fun metadataIsWrittenForEpub3() {
        val f = file(TestEpubs.epub3())
        val book = EpubBook.open(f)
        EpubMetadataWriter.apply(book, EpubDetails(title = "New Title", authors = listOf("Ann Author"), series = "Saga", seriesIndex = 1.5), java.time.Instant.parse("2026-01-02T03:04:05.678Z"))
        book.writeTo(f)
        val m = EpubReader.read(f)
        assertEquals("New Title", m.title)
        assertEquals(listOf("Ann Author"), m.authors)
        assertEquals("Saga", m.series)
        assertEquals(1.5, m.seriesIndex!!, 0.0)
        val opf = EpubBook.open(f).text("OEBPS/content.opf")!!
        assertTrue(opf, opf.contains("Ann Illustrator"))
        assertFalse(opf, opf.contains("Old Series"))
        assertFalse(opf, opf.contains("Old Author"))
        assertTrue(opf, opf.contains("<meta property=\"dcterms:modified\">2026-01-02T03:04:05Z</meta>"))
        assertEquals(1, Regex("dcterms:modified").findAll(opf).count())
        assertTrue(opf, opf.contains("property=\"collection-type\""))
        assertTrue(opf, opf.contains("xmlns:dc=\"http://purl.org/dc/elements/1.1/\""))
    }

    @Test fun coverIsReplacedOrAdded() {
        val f = file(TestEpubs.epub3())
        val book = EpubBook.open(f)
        EpubMetadataWriter.setCover(book, TestBooks.JPEG)
        book.writeTo(f)
        assertArrayEquals(TestBooks.JPEG, EpubReader.read(f).cover)
        assertEquals("image/jpeg", EpubBook.open(f).manifest().single { it.path == "OEBPS/images/cover.png" }.mediaType)

        val noCover = file(TestBooks.epub(cover = null))
        val b2 = EpubBook.open(noCover)
        EpubMetadataWriter.setCover(b2, TestBooks.JPEG)
        b2.writeTo(noCover)
        assertArrayEquals(TestBooks.JPEG, EpubReader.read(noCover).cover)
        assertTrue(EpubBook.open(noCover).paths.contains("OEBPS/cover.jpg"))
    }
}
