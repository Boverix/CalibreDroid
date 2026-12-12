package net.calibredroid.local

import net.calibredroid.local.metadata.EpubReader
import net.calibredroid.local.metadata.MetadataExtractor
import net.calibredroid.testing.FakeImageTools
import net.calibredroid.testing.TestBooks
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MetadataReadersTest {
    @get:Rule val tmp = TemporaryFolder()
    private val images = FakeImageTools()
    private val extractor = MetadataExtractor(images)

    private fun file(name: String, bytes: ByteArray) = tmp.newFile(name).apply { writeBytes(bytes) }

    @Test
    fun epub2() {
        val m = extractor.extract(file("x.epub", TestBooks.epub()), "whatever.epub")
        assertEquals("Foundation", m.title)
        assertEquals(listOf("Isaac Asimov"), m.authors) // illustrator dropped
        assertEquals("Foundation", m.series)
        assertEquals(1.0, m.seriesIndex)
        assertEquals(listOf("Science Fiction"), m.tags)
        assertEquals("<p>Psychohistory &amp; the fall of an empire.</p>", m.comments)
        assertEquals("Gnome Press", m.publisher)
        assertEquals("1951-05-01", m.pubdate)
        assertEquals(listOf("en"), m.languages)
        assertEquals(4.0, m.rating)
        assertEquals(mapOf("isbn" to "9780553293357"), m.identifiers)
        assertArrayEquals(TestBooks.JPEG, m.cover) // "../images/my%20cover.jpg" resolved and decoded
    }

    @Test
    fun epub3CoverImageProperty() {
        val m = extractor.extract(file("y.epub", TestBooks.epub(epub3Cover = true)), "y.epub")
        assertArrayEquals(TestBooks.JPEG, m.cover)
    }

    @Test
    fun resolvesRelativePaths() {
        assertEquals("images/a.jpg", EpubReader.resolve("OEBPS", "../images/a.jpg"))
        assertEquals("OEBPS/img/a.jpg", EpubReader.resolve("OEBPS", "./img/a.jpg"))
        assertEquals("a.jpg", EpubReader.resolve("", "a.jpg"))
    }

    @Test
    fun fb2() {
        val m = extractor.extract(file("p.fb2", TestBooks.fb2()), "p.fb2")
        assertEquals("Roadside Picnic", m.title)
        assertEquals(listOf("Arkady Strugatsky", "Boris Strugatsky"), m.authors)
        assertEquals("Noon Universe", m.series)
        assertEquals(3.0, m.seriesIndex)
        assertEquals(listOf("sf", "adventure"), m.tags)
        assertEquals("<p>The Zone.</p><p>Stalkers &amp; artifacts.</p>", m.comments)
        assertEquals("Macmillan", m.publisher)
        assertEquals("1977", m.pubdate)
        assertEquals(listOf("ru"), m.languages)
        assertArrayEquals(TestBooks.JPEG, m.cover)
    }

    @Test
    fun mobi() {
        val m = extractor.extract(file("k.azw3", TestBooks.mobi()), "k.azw3")
        assertEquals("Kindred", m.title) // EXTH 503 wins over the full name
        assertEquals(listOf("Octavia E. Butler"), m.authors)
        assertEquals("Doubleday", m.publisher)
        assertEquals(listOf("Fiction", "Classics"), m.tags)
        assertEquals(listOf("en"), m.languages)
        assertArrayEquals(TestBooks.JPEG, m.cover)
    }

    @Test
    fun pdfUsesFileNameAndRenderedCover() {
        val m = extractor.extract(file("d.pdf", "%PDF-1.4".toByteArray()), "The Dispossessed - Ursula K. Le Guin.pdf")
        assertEquals("The Dispossessed", m.title)
        assertEquals(listOf("Ursula K. Le Guin"), m.authors)
        assertArrayEquals(images.pdfCover, m.cover)
    }

    @Test
    fun damagedFileFallsBackToFileName() {
        val m = extractor.extract(file("bad.epub", "not a zip".toByteArray()), "Some_Title.epub")
        assertEquals("Some Title", m.title)
        assertEquals(emptyList<String>(), m.authors)
        assertNull(m.cover)
    }
}
