package net.calibredroid

import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import net.calibredroid.data.Book
import net.calibredroid.data.BookMetadata
import net.calibredroid.data.CalibreJson
import net.calibredroid.data.SearchResult
import net.calibredroid.network.CalibreUrls
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ModelsTest {
    private val json = CalibreJson

    @Test
    fun parsesSearch() {
        val r = json.decodeFromString(
            SearchResult.serializer(),
            """{"total_num": 3, "sort_order": "desc", "num_books_without_search": 3, "offset": 0,
               "num": 3, "sort": "timestamp", "base_url": "/ajax/search/Calibre_Library",
               "query": "", "library_id": "Calibre_Library", "book_ids": [3, 1, 2], "vl": ""}"""
        )
        assertEquals(listOf(3, 1, 2), r.bookIds)
        assertEquals(3, r.totalNum)
    }

    @Test
    fun parsesBooksWithNullsAndExtras() {
        // Shape of calibre's book_to_json() output, trimmed.
        val text = """{
          "1": {"title": "Foundation", "authors": ["Isaac Asimov"], "series": "Foundation",
                "series_index": 1.0, "tags": ["SF"], "comments": "<p>Psychohistory</p>",
                "rating": 4.5, "pubdate": "1951-05-01T00:00:00+00:00", "languages": ["eng"],
                "identifiers": {"isbn": "123"}, "user_metadata": {},
                "cover": "/get/cover/1/Calibre_Library", "thumbnail": "/get/thumb/1/Calibre_Library",
                "format_metadata": {"epub": {"path": "/x", "size": 1234, "mtime": "2024-01-01T00:00:00+00:00"}},
                "formats": ["epub", "pdf"], "main_format": {"epub": "/get/epub/1/Calibre_Library"},
                "other_formats": {"pdf": "/get/pdf/1/Calibre_Library"}, "category_urls": {}},
          "2": {"title": "Untitled", "authors": null, "series": null, "series_index": 2.5, "formats": []},
          "9": null
        }"""
        val m = json.decodeFromString(MapSerializer(String.serializer(), BookMetadata.serializer().nullable), text)
        val b1 = Book(1, m["1"]!!)
        assertEquals("Foundation [1]", b1.seriesText)
        assertEquals("epub", b1.preferredFormat)
        assertEquals(1234L, b1.meta.formatMetadata["epub"]?.size)
        val b2 = Book(2, m["2"]!!)
        assertEquals("Unknown", b2.authorsText)
        assertNull(b2.seriesText)
        assertNull(b2.preferredFormat)
        assertNull(m["9"])
    }

    @Test
    fun normalizesUrlsAndBuildsGetPaths() {
        val base = CalibreUrls.normalizeBaseUrl(" 192.168.1.42:8080 ")!!
        assertEquals("http://192.168.1.42:8080/", base.toString())
        val prefixed = CalibreUrls.normalizeBaseUrl("https://example.org/calibre")!!
        val urls = CalibreUrls(prefixed)
        assertEquals("https://example.org/calibre/get/thumb/7/My%20Library?sz=300x400", urls.thumbnail("My Library", 7))
        assertEquals("https://example.org/calibre/get/epub/7/Lib", urls.format("Lib", 7, "EPUB").toString())
        assertNull(CalibreUrls.normalizeBaseUrl("   "))
    }
}
