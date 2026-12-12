package net.calibredroid.local

import net.calibredroid.testing.FakeImageTools
import net.calibredroid.testing.TestBooks
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LibraryCategoriesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val library by lazy { LocalLibrary(tmp.root, FakeImageTools()) }

    private fun add(title: String, authors: List<String>, series: String? = null, tags: List<String> = emptyList()) =
        library.add("$title.epub", TestBooks.epub(title = title, authors = authors, series = series, tags = tags).inputStream())

    @Test
    fun countsAndSortsLikeTheTagBrowser() {
        add("Foundation", listOf("Isaac Asimov"), "Foundation", listOf("SF", "Classics"))
        add("I, Robot", listOf("Isaac Asimov"), tags = listOf("sf")) // same tag, other case
        add("Kindred", listOf("Octavia E. Butler"), tags = listOf("Fantasy"))
        add("The Talisman", listOf("Stephen King", "Peter Straub"))

        // Authors sort by last name, like calibre's author_sort.
        val authors = library.categories(CategoryField.AUTHORS)
        assertEquals(listOf("Isaac Asimov", "Octavia E. Butler", "Stephen King", "Peter Straub"), authors.map { it.name })
        assertEquals(2, authors.first().count)

        val tags = library.categories(CategoryField.TAGS)
        assertEquals(listOf("Classics" to 1, "Fantasy" to 1, "SF" to 2), tags.map { it.name to it.count })
        assertEquals(listOf("SF", "Classics", "Fantasy"), library.categories(CategoryField.TAGS, "popularity", ascending = false).map { it.name })
        assertEquals(listOf("Foundation"), library.categories(CategoryField.SERIES).map { it.name })
        assertEquals(listOf("EPUB" to 4), library.categories(CategoryField.FORMATS).map { it.name to it.count })
    }

    @Test
    fun itemQueriesFindExactlyTheirBooks() {
        add("Foundation", listOf("Isaac Asimov"))
        add("Asimov's Guide", listOf("Isaac Asimov Jr."))
        add("Quotes", listOf("A \"Quoted\" Author"))
        val q = CategoryField.AUTHORS.query("Isaac Asimov")
        assertEquals("authors:\"=Isaac Asimov\"", q)
        assertEquals(listOf("Foundation"), library.search(q).map { library.get(it)!!.title })
        assertEquals(listOf("Quotes"), library.search(CategoryField.AUTHORS.query("A \"Quoted\" Author")).map { library.get(it)!!.title })
    }
}
