package net.calibredroid.local.epub

import net.calibredroid.testing.TestBooks
import net.calibredroid.testing.TestEpubs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EpubPolishTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun open(bytes: ByteArray = TestEpubs.epub3()) =
        EpubBook.open(tmp.newFile("b${System.nanoTime()}.epub").apply { writeBytes(bytes) })

    private val ch1 = "OEBPS/text/chapter 1.xhtml"
    private val ch2 = "OEBPS/text/ch2.xhtml"

    @Test fun punctuationIsSmartenedOutsideMarkupAndPre() {
        val html = """<p class="a">"Hello," she said -- it's the '90s... Isn't it?</p><pre>"keep" -- this</pre><p title="don't">'Quoted' <i>"x"</i></p>"""
        val out = Punctuation.smarten(html)
        assertTrue(out, out.contains("<p class=\"a\">“Hello,” she said — it’s the ’90s… Isn’t it?</p>"))
        assertTrue(out, out.contains("<pre>\"keep\" -- this</pre>"))
        assertTrue(out, out.contains("title=\"don't\"")) // attributes untouched
        assertTrue(out, out.contains("‘Quoted’ <i>“x”</i>"))
        assertEquals("“a” &amp; ‘b’", Punctuation.smartenText("&quot;a&quot; &amp; 'b'"))
    }

    @Test fun unusedCssRulesAreRemovedConservatively() {
        val book = open()
        val used = UsedNames.of(book.manifest().filter { it.isHtml }.map { book.text(it.path)!! })
        val r = CssCleaner.clean(book.text("OEBPS/styles/main.css")!!, used)
        val css = r.css
        assertFalse(css, css.contains(".ghost { color: red; }"))
        assertFalse(css, css.contains("never-used"))
        assertTrue(css, css.contains("p.first { text-indent: 0; }"))
        assertTrue(css, css.contains("h2 { margin: 1em; }")) // #nothere dropped, h2 kept
        assertFalse(css, css.contains("#nothere"))
        assertTrue(css, css.contains("@font-face"))
        assertTrue(css, css.contains("span.label:not(.ghost)")) // :not(.ghost) does not count
        assertTrue(css, css.contains("a[href=\"x{y}\"] { color: blue; }"))
        assertFalse(css, css.contains("@media print")) // emptied @media goes too
        assertTrue(css, css.contains("@media screen { .first { color: black; } }"))
        assertTrue(css, css.contains("/* a comment { with braces } */"))
        assertEquals(3, r.removedRules) // .ghost, the .ghost rule inside @media print, and the emptied @media print
        assertTrue(CssCleaner.mayMatch("p.first", used))
        assertFalse(CssCleaner.mayMatch("table td", used))
        assertTrue(CssCleaner.mayMatch("svg|rect", used)) // unknown syntax: kept
    }

    @Test fun unusedFilesAreFoundAndRemoved() {
        val book = open()
        val unused = EpubPolisher.unusedFiles(book).map { it.path }.toSet()
        assertEquals(setOf("OEBPS/styles/unused.css", "OEBPS/fonts/Old.otf", "OEBPS/images/stray.png"), unused)
        EpubPolisher.removeUnusedFiles(book)
        assertFalse("OEBPS/images/stray.png" in book)
        assertTrue("OEBPS/images/map.png" in book) // used by chapter 1
        assertTrue("OEBPS/images/cover.png" in book) // the cover
        assertTrue("OEBPS/fonts/Serif.ttf" in book) // used by the CSS
        assertNull(book.manifestElementFor("OEBPS/fonts/Old.otf"))
    }

    @Test fun tocIsReadFromNavAndNcx() {
        val book = open()
        assertEquals(listOf(
            TocEntry("Chapter One", ch1, 1), TocEntry("A section", "$ch1#s1", 2), TocEntry("Chapter Two", ch2, 1),
        ), EpubToc.read(book))
        val epub2 = open(TestBooks.epub())
        assertEquals(emptyList<TocEntry>(), EpubToc.read(epub2))
    }

    @Test fun tocIsRebuiltFromHeadings() {
        val book = open()
        val report = EpubPolisher.rebuildToc(book, "Title")
        assertTrue(report, report.contains("4 entries"))
        val toc = EpubToc.read(book)
        assertEquals(listOf("Chapter One", "A section", "Chapter Two", "Deep & low"), toc.map { it.title })
        assertEquals(listOf(1, 2, 1, 2), toc.map { it.level }) // h1, h2, h1, h3 -> levels by rank
        assertEquals(ch1, toc[0].target) // a heading at the top links to the file
        assertEquals("$ch1#s1", toc[1].target) // an existing id is reused
        assertTrue(toc[3].target.startsWith("$ch2#toc_"))
        assertTrue(book.text(ch2)!!.contains("<h3 id=\"${toc[3].target.substringAfter('#')}\">Deep &amp; low</h3>"))
        // The NCX was rewritten too, nested and well formed.
        val ncx = book.text("OEBPS/toc.ncx")!!
        assertNull(XmlText.problem(ncx))
        assertTrue(ncx, ncx.contains("<meta name=\"dtb:depth\" content=\"2\"/>"))
        assertTrue(ncx, ncx.contains("<content src=\"text/chapter%201.xhtml#s1\"/>"))
        assertNull(XmlText.problem(book.text("OEBPS/nav.xhtml")!!))
        assertTrue(book.text("OEBPS/nav.xhtml")!!.contains("<h1>Contents</h1>"))
    }

    @Test fun tocCanBeAddedToAnEpub2WithoutOne() {
        val book = open(TestBooks.epub())
        EpubToc.write(book, listOf(TocEntry("Start", "OEBPS/text/ch1.xhtml")), "Foundation")
        assertEquals(listOf(TocEntry("Start", "OEBPS/text/ch1.xhtml")), EpubToc.read(book))
        assertEquals("OEBPS/toc.ncx", EpubToc.ncxPath(book))
    }

    @Test fun polishRunsTheChosenSteps() {
        val book = open()
        val report = EpubPolisher.polish(book, PolishOptions(smartenPunctuation = true, removeUnusedCss = true, removeUnusedFiles = true))
        assertEquals(3, report.lines.size)
        assertTrue(book.text(ch1)!!.contains("it’s"))
        assertTrue(book.text(ch1)!!.contains("<pre>\"keep\" -- this</pre>"))
    }

    @Test fun renamingUpdatesEveryReference() {
        val book = open()
        val changed = EpubEditor.rename(book, ch1, "OEBPS/chapters/one.xhtml")
        val moved = book.text("OEBPS/chapters/one.xhtml")!!
        assertTrue(moved, moved.contains("href=\"../styles/main.css\""))
        assertTrue(moved, moved.contains("src=\"../images/map.png\""))
        assertTrue(moved, moved.contains("href=\"../text/ch2.xhtml#end\"")) // its own links, from its new place
        assertTrue(book.text(ch2)!!.contains("href=\"../chapters/one.xhtml#s1\""))
        assertTrue(book.text("OEBPS/nav.xhtml")!!.contains("href=\"chapters/one.xhtml#s1\""))
        assertTrue(book.text("OEBPS/toc.ncx")!!.contains("src=\"chapters/one.xhtml\""))
        assertEquals("OEBPS/chapters/one.xhtml", book.spine().first())
        assertTrue(changed >= 4)

        EpubEditor.rename(book, "OEBPS/fonts/Serif.ttf", "OEBPS/fonts/Body Serif.ttf")
        assertTrue(book.text("OEBPS/styles/main.css")!!.contains("url(../fonts/Body%20Serif.ttf)"))
        assertTrue(runCatching { EpubEditor.rename(book, "OEBPS/images/map.png", "OEBPS/images/cover.png") }.isFailure)
        assertTrue(runCatching { EpubEditor.rename(book, book.opfPath, "x.opf") }.isFailure)
        assertTrue(runCatching { EpubEditor.rename(book, "OEBPS/images/map.png", "../map.png") }.isFailure)
    }

    @Test fun deletingRemovesManifestAndSpineEntries() {
        val book = open()
        assertEquals(listOf(ch1), EpubReferences.referrers(book, "OEBPS/images/map.png"))
        EpubEditor.delete(book, ch2)
        assertEquals(listOf(ch1), book.spine())
        assertNull(book.manifestElementFor(ch2))
        assertFalse(ch2 in book)
    }

    @Test fun savingRefusesMalformedXml() {
        val book = open()
        assertTrue(EpubEditor.save(book, ch2, "<html><body><p>unclosed</body></html>") != null)
        assertTrue(book.text(ch2)!!.contains("The end."))
        assertNull(EpubEditor.save(book, ch2, "<html xmlns=\"http://www.w3.org/1999/xhtml\"><body><p>New&nbsp;text</p></body></html>"))
        assertTrue(book.text(ch2)!!.contains("New&nbsp;text")) // saved as written
        assertNull(EpubEditor.save(book, "OEBPS/styles/main.css", "body { color: red }"))
        assertTrue(EpubEditor.save(book, book.opfPath, "<package>") != null)
    }

    @Test fun filesAreListedByGroupAndReadingOrder() {
        val files = EpubEditor.files(open())
        assertEquals(ch1, files.first().path)
        assertEquals(ch2, files[1].path)
        assertTrue(files.single { it.path == "OEBPS/content.opf" }.protected)
        assertTrue(files.single { it.path == "OEBPS/nav.xhtml" }.protected)
        assertFalse(files.single { it.path == "OEBPS/images/map.png" }.editable)
        assertEquals(BookFile.Group.FONTS, files.single { it.path == "OEBPS/fonts/Serif.ttf" }.group)
    }
}
