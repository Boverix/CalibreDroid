package net.calibredroid.local.fts

import net.calibredroid.local.LocalLibrary
import net.calibredroid.testing.FakeImageTools
import net.calibredroid.testing.JdbcFtsDatabase
import net.calibredroid.testing.TestBooks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FullTextSearchTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun epub(title: String, body: String) = TestBooks.zip(
        "mimetype" to "application/epub+zip".toByteArray(),
        "META-INF/container.xml" to """<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OPS/book.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""".toByteArray(),
        "OPS/book.opf" to """<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>$title</dc:title></metadata>
            <manifest><item id="c2" href="text/c2.xhtml" media-type="application/xhtml+xml"/><item id="c1" href="text/c1.xhtml" media-type="application/xhtml+xml"/><item id="css" href="s.css" media-type="text/css"/></manifest>
            <spine><itemref idref="c1"/><itemref idref="c2"/></spine></package>""".toByteArray(),
        "OPS/text/c1.xhtml" to """<?xml version="1.0" encoding="utf-8"?><html xmlns="http://www.w3.org/1999/xhtml"><head><title>Ignored head</title><style>p{color:red}</style></head>
            <body><h1>Chapter&#160;One</h1><p>$body</p></body></html>""".toByteArray(),
        "OPS/text/c2.xhtml" to "<html><body><p>The end &amp; after.</p><script>var hidden = 1</script></body></html>".toByteArray(),
        "OPS/s.css" to "p { color: blue }".toByteArray(),
    )

    @Test fun extractsEpubTextInSpineOrder() {
        val f = tmp.newFile("a.epub").apply { writeBytes(epub("A", "Psychohistory predicts the <i>fall</i> of the Galactic Empire.")) }
        val text = TextExtractor.extract(f, "epub")
        assertTrue(text, text.startsWith("Chapter One"))
        assertTrue(text.contains("Psychohistory predicts the fall of the Galactic Empire."))
        assertTrue(text.indexOf("Galactic") < text.indexOf("The end & after."))
        assertTrue(!text.contains("color") && !text.contains("hidden") && !text.contains("Ignored head"))
    }

    @Test fun extractsFb2BodyOnly() {
        val f = tmp.newFile("a.fb2").apply { writeBytes(TestBooks.fb2()) }
        assertEquals("Text", TextExtractor.extract(f, "fb2"))
    }

    @Test fun palmDocDecompression() {
        val compressed = "hello".toByteArray() + byteArrayOf(0xE8.toByte(), 0x80.toByte(), 0x31, 0x02, 'x'.code.toByte(), 'y'.code.toByte())
        assertEquals("hello helloxy", String(TextExtractor.palmDocDecompress(compressed)))
    }

    @Test fun trailingEntriesAreRemoved() {
        // flags 0b11: one multibyte byte count (low 2 bits + 1) and one sized entry (size 3, backward varint 0x83).
        val data = "text".toByteArray() + byteArrayOf(0x00) + byteArrayOf(9, 9, 0x83.toByte())
        assertEquals(4, TextExtractor.trailingSize(data, 0b11))
    }

    @Test fun extractsMobiText() {
        val mobi = TestBooks.mobi()
        val r0 = 78 + 3 * 8 + 2
        mobi[r0 + 1] = 2 // PalmDOC compression
        mobi[r0 + 9] = 1 // one text record
        val f = tmp.newFile("k.mobi").apply { writeBytes(mobi) }
        assertEquals("text", TextExtractor.extract(f, "mobi"))
    }

    @Test fun matchExpressionsAreAlwaysValid() {
        assertEquals("\"galactic\" \"empire\"", FullTextIndex.toMatchExpression("Galactic Empire"))
        assertEquals("\"fall of the\" \"psycho*\"", FullTextIndex.toMatchExpression("\"fall of the\" psycho*"))
        assertEquals("\"don t\"", FullTextIndex.toMatchExpression("don't"))
        assertEquals("\"near\"", FullTextIndex.toMatchExpression("( NEAR )"))
        assertNull(FullTextIndex.toMatchExpression("\"\" - *"))
    }

    @Test fun indexesSearchesAndKeepsUpToDate() {
        val library = LocalLibrary(tmp.root.resolve("lib"), FakeImageTools())
        library.add("Foundation.epub", epub("Foundation", "Psychohistory predicts the fall of the Galactic Empire. Café Trantor.").inputStream())
        library.add("Dune.epub", epub("Dune", "The spice must flow on Arrakis. Fear is the mind-killer.").inputStream())
        library.add("p.fb2", TestBooks.fb2().inputStream())
        library.add("k.azw3", TestBooks.mobi().inputStream()) // unsupported (uncompressed flag 0): recorded as failed
        val db = JdbcFtsDatabase(tmp.root.resolve("lib/${FullTextIndex.FILE_NAME}"))
        val fts = FullTextIndex(library, db)
        assertFalse(fts.status.value.complete) // not counted until the first update
        fts.update()
        assertEquals(4, fts.status.value.total)
        val st = fts.status.value
        assertEquals(3, st.indexed)
        assertEquals(1, st.failed)
        assertTrue(st.complete)

        val foundation = library.search("title:Foundation", "title", true).single()
        val dune = library.search("title:Dune", "title", true).single()
        val hits = fts.search("galactic empire")
        assertEquals(listOf(foundation), hits.map { it.bookId })
        assertEquals("epub", hits.single().format)
        val snippet = hits.single().snippets.single()
        assertTrue(snippet, snippet.contains("${FullTextIndex.MATCH_START}Galactic${FullTextIndex.MATCH_END}"))
        assertEquals(listOf(foundation), fts.search("cafe").map { it.bookId }) // accents ignored
        assertEquals(listOf(dune), fts.search("\"mind killer\"").map { it.bookId })
        assertEquals(emptyList<Int>(), fts.search("\"killer mind\"").map { it.bookId })
        assertEquals(listOf(dune), fts.search("arrak*").map { it.bookId })
        assertEquals(setOf(foundation, dune), fts.search("the").map { it.bookId }.toSet())
        assertEquals(listOf(dune), fts.search("the", restrictTo = setOf(dune)).map { it.bookId })
        assertEquals(emptyList<Int>(), fts.search("NEAR(").map { it.bookId })

        // Reopening keeps the index; nothing is indexed twice.
        var extracted = 0
        val again = FullTextIndex(library, db) { f, fmt -> extracted++; TextExtractor.extract(f, fmt) }
        again.update()
        assertEquals(0, extracted)

        // Deleted books leave the index.
        library.delete(dune)
        again.update()
        assertEquals(emptyList<Int>(), again.search("arrakis").map { it.bookId })
        assertEquals(2, again.status.value.indexed)
        db.close()
    }

    @Test fun creatingTheIndexDoesNoIo() {
        val library = LocalLibrary(tmp.root.resolve("lib"), FakeImageTools())
        var used = 0
        val db = object : FtsDatabase {
            override fun execute(sql: String, args: List<Any?>) { used++; throw IllegalStateException("no FTS4") }
            override fun query(sql: String, args: List<Any?>): List<List<String?>> { used++; return emptyList() }
            override fun <T> transaction(block: () -> T): T = block()
            override fun close() {}
        }
        val fts = FullTextIndex(library, db)
        assertEquals(0, used)
        // A database without FTS4 makes the search unavailable instead of crashing.
        fts.update()
        assertTrue(fts.status.value.unavailable)
        assertTrue(fts.status.value.complete)
        assertEquals(emptyList<FtsMatch>(), fts.search("anything"))
        fts.close()
    }
}
