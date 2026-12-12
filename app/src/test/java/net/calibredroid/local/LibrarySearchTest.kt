package net.calibredroid.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class LibrarySearchTest {
    private fun rec(id: Int, title: String, authors: List<String>, vararg extra: Pair<String, Any?>): LocalBookRecord {
        val m = extra.toMap()
        return LocalBookRecord(
            id = id, uuid = "u$id", title = title, authors = authors,
            series = m["series"] as String?, seriesIndex = m["index"] as Double?,
            tags = (m["tags"] as List<*>?).orEmpty().map { it as String }, rating = m["rating"] as Double?,
            pubdate = m["pubdate"] as String?, publisher = m["publisher"] as String?,
            timestamp = "2024-01-0${id}T00:00:00Z", lastModified = "2024-01-01T00:00:00Z",
            formats = ((m["formats"] as List<*>?)?.map { it as String } ?: listOf("epub")).associateWith { FormatFile("f.$it", 10, "") },
        )
    }

    private val books = listOf(
        rec(1, "Foundation", listOf("Isaac Asimov"), "series" to "Foundation", "index" to 1.0, "tags" to listOf("Science Fiction"), "rating" to 4.0, "pubdate" to "1951-05-01"),
        rec(2, "The Left Hand of Darkness", listOf("Ursula K. Le Guin"), "tags" to listOf("Science Fiction", "Hugo"), "rating" to 5.0, "pubdate" to "1969-03-01"),
        rec(3, "Kindred", listOf("Octavia E. Butler"), "tags" to listOf("Historical"), "formats" to listOf("mobi", "pdf"), "pubdate" to "1979-06-01"),
        rec(4, "Les Misérables", listOf("Victor Hugo"), "publisher" to "Lacroix", "pubdate" to "1862-01-01"),
        rec(5, "Foundation and Empire", listOf("Isaac Asimov"), "series" to "Foundation", "index" to 2.0, "rating" to 3.0),
    )

    private fun ids(q: String) = books.filter { LibrarySearch.compile(q).matches(it) }.map { it.id }

    @Test fun empty() = assertEquals(listOf(1, 2, 3, 4, 5), ids("  "))
    @Test fun plainWordsAreAnded() = assertEquals(listOf(5), ids("foundation empire"))
    @Test fun plainWordSearchesAuthorsTagsSeries() = assertEquals(listOf(2, 4), ids("hugo"))
    @Test fun accentsAndCaseIgnored() = assertEquals(listOf(4), ids("MISERABLES"))
    @Test fun phrase() = assertEquals(listOf(2), ids("\"hand of darkness\""))
    @Test fun field() = assertEquals(listOf(1, 5), ids("author:asimov"))
    @Test fun quotedFieldValue() = assertEquals(listOf(2), ids("author:\"le guin\""))
    @Test fun exact() = assertEquals(listOf(1), ids("title:\"=foundation\""))
    @Test fun regex() = assertEquals(listOf(1, 5), ids("title:~^found"))
    @Test fun orAndNot() = assertEquals(listOf(3, 4), ids("not tags:\"science fiction\" and (author:butler or author:hugo)"))
    @Test fun fieldTrueFalse() = assertEquals(listOf(2, 3, 4), ids("series:false"))
    @Test fun formats() = assertEquals(listOf(3), ids("formats:pdf"))
    @Test fun rating() = assertEquals(listOf(1, 2), ids("rating:>=4"))
    @Test fun pubdateYearPrecision() = assertEquals(listOf(3), ids("pubdate:1979"))
    @Test fun pubdateBefore() = assertEquals(listOf(1, 4), ids("pubdate:<1960"))
    @Test fun unknownPrefixIsText() = assertEquals(emptyList<Int>(), ids("Star Wars: Episode"))

    @Test fun syntaxErrors() {
        assertThrows(SearchSyntaxException::class.java) { LibrarySearch.compile("(author:asimov") }
        assertThrows(SearchSyntaxException::class.java) { LibrarySearch.compile("title:\"open") }
        assertThrows(SearchSyntaxException::class.java) { LibrarySearch.compile("rating:>abc") }
        assertThrows(SearchSyntaxException::class.java) { LibrarySearch.compile("author:asimov or") }
    }

    @Test fun sorting() {
        fun sorted(key: String, asc: Boolean) = books.sortedWith(LibrarySearch.comparator(key, asc)).map { it.id }
        assertEquals(listOf(1, 5, 3, 2, 4), sorted("title", true)) // "Left Hand of Darkness, The"; "Les" is not an English article
        // Asimov, Butler, then "Guin, Ursula K. Le" (calibre copies the last word) before "Hugo, Victor"
        assertEquals(listOf(1, 5, 3, 2, 4), sorted("authors", true))
        assertEquals(listOf(5, 4, 3, 2, 1), sorted("timestamp", false))
        assertEquals(listOf(1, 5, 2, 3, 4), sorted("series", true))
        assertThrows(SearchSyntaxException::class.java) { LibrarySearch.comparator("nonsense", true) }
    }

    @Test fun sortNames() {
        assertEquals("Hobbit, The", LibrarySearch.titleSort("The Hobbit"))
        assertEquals("Asimov, Isaac", LibrarySearch.authorSort("Isaac Asimov"))
        assertEquals("Plato", LibrarySearch.authorSort("Plato"))
    }
}
