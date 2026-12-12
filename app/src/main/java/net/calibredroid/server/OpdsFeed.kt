package net.calibredroid.server

import net.calibredroid.local.BookFormats
import net.calibredroid.local.CategoryField
import net.calibredroid.local.LocalLibrary
import net.calibredroid.local.SearchSyntaxException
import java.net.URLEncoder
import java.time.Instant

/**
 * An OPDS 1.2 catalog (Atom), the format e-reader apps such as KOReader, Moon+ Reader
 * or Thorium use to browse and download from calibre. Like calibre's, the root is a
 * navigation feed: newest, by title, and by author, series, tag, publisher and language.
 */
internal object OpdsFeed {
    private const val PAGE_SIZE = 50
    private const val CATEGORY_PAGE_SIZE = 100
    private const val ACQ = "application/atom+xml;profile=opds-catalog;kind=acquisition"
    private const val NAV = "application/atom+xml;profile=opds-catalog;kind=navigation"
    private val BROWSE = listOf(CategoryField.AUTHORS, CategoryField.SERIES, CategoryField.TAGS, CategoryField.PUBLISHER, CategoryField.LANGUAGES)

    /** "&vl=…" for links inside a virtual library ([first]: as the first query parameter). */
    private fun v(vl: String?, first: Boolean = false) =
        if (vl.isNullOrEmpty()) "" else (if (first) "?" else "&amp;") + "vl=" + enc(vl)

    private fun StringBuilder.feedStart(library: LocalLibrary, base: String, id: String, title: String, vl: String? = null) {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        append("<feed xmlns=\"http://www.w3.org/2005/Atom\" xmlns:dc=\"http://purl.org/dc/terms/\" ")
        append("xmlns:opds=\"http://opds-spec.org/2010/catalog\" xmlns:opensearch=\"http://a9.com/-/spec/opensearch/1.1/\">")
        append("<id>urn:calibredroid:${x(library.libraryId)}:${x(id)}</id>")
        append("<title>${x(title)}</title><updated>${Instant.now()}</updated>")
        append("<author><name>Calibredroid</name></author>")
        append("<link rel=\"start\" type=\"$NAV\" href=\"$base/opds${v(vl, true)}\"/>")
        append("<link rel=\"alternate\" type=\"application/opds+json\" href=\"$base/opds2${v(vl, true)}\"/>")
        append("<link rel=\"search\" type=\"application/opensearchdescription+xml\" href=\"$base/opds/opensearch.xml${v(vl, true)}\"/>")
    }

    private fun StringBuilder.navEntry(id: String, title: String, content: String, href: String, type: String) {
        append("<entry><title>${x(title)}</title><id>urn:calibredroid:${x(id)}</id><updated>${Instant.now()}</updated>")
        append("<content type=\"text\">${x(content)}</content>")
        append("<link rel=\"subsection\" type=\"$type\" href=\"$href\"/></entry>")
    }

    /** The start page: newest books, by title, and the categories that have entries. */
    fun root(library: LocalLibrary, base: String, vl: String? = null): String = buildString {
        feedStart(library, base, "root:${vl.orEmpty()}", vl ?: library.libraryName, vl)
        append("<link rel=\"self\" type=\"$NAV\" href=\"$base/opds${v(vl, true)}\"/>")
        val n = library.count(vl)
        navEntry("newest:${vl.orEmpty()}", "Newest", "$n books, most recently added first", "$base/opds/books?sort=timestamp${v(vl)}", ACQ)
        navEntry("title:${vl.orEmpty()}", "Title", "$n books by title", "$base/opds/books?sort=title${v(vl)}", ACQ)
        for (f in BROWSE) {
            val count = library.categories(f, vl = vl).size
            if (count == 0) continue
            navEntry("${f.key}:${vl.orEmpty()}", "By ${f.label.lowercase()}", "$count ${f.label.lowercase()}", "$base/opds/category/${f.key}${v(vl, true)}", NAV)
        }
        // calibre's virtual libraries, each a catalog of its own.
        if (vl == null) {
            for ((name, search) in library.virtualLibraries()) {
                navEntry("vl:$name", "Virtual library: $name", search, "$base/opds?vl=${enc(name)}", NAV)
            }
        }
        append("</feed>")
    }

    /** All authors (or series, tags…), each linking to its books. */
    fun category(library: LocalLibrary, base: String, field: CategoryField, offset: Int, vl: String? = null): String {
        val items = library.categories(field, vl = vl)
        val start = offset.coerceIn(0, maxOf(0, items.size))
        val self = "$base/opds/category/${field.key}"
        return buildString {
            feedStart(library, base, "${field.key}:${vl.orEmpty()}:$start", field.label, vl)
            append("<opensearch:totalResults>${items.size}</opensearch:totalResults>")
            append("<link rel=\"self\" type=\"$NAV\" href=\"$self?offset=$start${v(vl)}\"/>")
            append("<link rel=\"up\" type=\"$NAV\" href=\"$base/opds${v(vl, true)}\"/>")
            if (start > 0) append("<link rel=\"previous\" type=\"$NAV\" href=\"$self?offset=${maxOf(0, start - CATEGORY_PAGE_SIZE)}${v(vl)}\"/>")
            if (start + CATEGORY_PAGE_SIZE < items.size) append("<link rel=\"next\" type=\"$NAV\" href=\"$self?offset=${start + CATEGORY_PAGE_SIZE}${v(vl)}\"/>")
            for (item in items.drop(start).take(CATEGORY_PAGE_SIZE)) {
                val sort = if (field == CategoryField.SERIES) "series" else "title"
                navEntry(
                    "${field.key}:${item.name}", item.name, "${item.count} book${if (item.count == 1) "" else "s"}",
                    "$base/opds/books?query=${enc(field.query(item.name))}&amp;sort=$sort${v(vl)}", ACQ,
                )
            }
            append("</feed>")
        }
    }

    /** Books matching [query] (all books when empty), [PAGE_SIZE] per page. */
    fun catalog(
        library: LocalLibrary, base: String, query: String, sort: String, offset: Int, search: Boolean = false, vl: String? = null,
        /** Results of a full-text search (full_text=y), in their order, instead of a metadata search. */
        fullTextIds: List<Int>? = null,
    ): String {
        val sortKey = sort.takeIf { it in setOf("timestamp", "title", "authors", "series", "rating", "pubdate") } ?: "timestamp"
        val ascending = sortKey in setOf("title", "authors", "series")
        val ids = fullTextIds ?: try {
            library.search(query, sortKey, ascending, vl)
        } catch (e: SearchSyntaxException) {
            emptyList()
        }
        val start = offset.coerceIn(0, maxOf(0, ids.size))
        val page = ids.drop(start).take(PAGE_SIZE)
        val lib = enc(library.libraryId)
        val self = (if (search) "$base/opds/search?query=${enc(query)}" else "$base/opds/books?query=${enc(query)}&amp;sort=$sortKey") + v(vl) + if (fullTextIds != null) "&amp;full_text=y" else ""
        fun pageLink(o: Int) = "$self&amp;offset=$o"
        val title = when {
            fullTextIds != null -> "Text: $query"
            search -> "Search: $query"
            query.isNotEmpty() -> query.substringAfter("\"=").removeSuffix("\"").ifEmpty { query }
            sortKey == "title" -> "By title"
            else -> "Newest"
        }

        return buildString {
            feedStart(library, base, "$sortKey:$query:${vl.orEmpty()}:$start", title, vl)
            append("<opensearch:totalResults>${ids.size}</opensearch:totalResults>")
            append("<opensearch:itemsPerPage>$PAGE_SIZE</opensearch:itemsPerPage>")
            append("<opensearch:startIndex>${start + 1}</opensearch:startIndex>")
            append("<link rel=\"self\" type=\"$ACQ\" href=\"${pageLink(start)}\"/>")
            append("<link rel=\"up\" type=\"$NAV\" href=\"$base/opds${v(vl, true)}\"/>")
            if (start > 0) append("<link rel=\"previous\" type=\"$ACQ\" href=\"${pageLink(maxOf(0, start - PAGE_SIZE))}\"/>")
            if (start + PAGE_SIZE < ids.size) append("<link rel=\"next\" type=\"$ACQ\" href=\"${pageLink(start + PAGE_SIZE)}\"/>")

            for (id in page) {
                val r = library.get(id) ?: continue
                append("<entry><title>${x(r.title)}</title>")
                r.authors.forEach { append("<author><name>${x(it)}</name></author>") }
                append("<id>urn:uuid:${x(r.uuid)}</id><updated>${x(r.lastModified)}</updated>")
                r.pubdate?.let { append("<dc:issued>${x(it.take(10))}</dc:issued>") }
                r.languages.forEach { append("<dc:language>${x(it)}</dc:language>") }
                r.publisher?.let { append("<dc:publisher>${x(it)}</dc:publisher>") }
                r.tags.forEach { append("<category term=\"${x(it)}\" label=\"${x(it)}\"/>") }
                r.series?.let { s ->
                    append("<content type=\"text\">${x(s)}${r.seriesIndex?.let { " [$it]" } ?: ""}</content>")
                }
                r.comments?.let { append("<summary type=\"html\">${x(it)}</summary>") }
                if (r.hasCover) {
                    append("<link rel=\"http://opds-spec.org/image\" type=\"image/jpeg\" href=\"$base/get/cover/$id/$lib\"/>")
                    append("<link rel=\"http://opds-spec.org/image/thumbnail\" type=\"image/jpeg\" href=\"$base/get/thumb/$id/$lib?sz=180x270\"/>")
                }
                for ((fmt, f) in r.formats.toSortedMap()) {
                    append("<link rel=\"http://opds-spec.org/acquisition\" type=\"${BookFormats.mimeType(fmt)}\" ")
                    append("href=\"$base/get/$fmt/$id/$lib\" length=\"${f.size}\" title=\"${fmt.uppercase()}\"/>")
                }
                append("</entry>")
            }
            append("</feed>")
        }
    }

    fun openSearch(base: String, vl: String? = null, fullText: Boolean = false) =
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
            "<OpenSearchDescription xmlns=\"http://a9.com/-/spec/opensearch/1.1/\">" +
            "<ShortName>Calibredroid</ShortName><Description>Search the library</Description>" +
            "<Url type=\"$ACQ\" template=\"$base/opds/search?query={searchTerms}${v(vl)}\"/>" +
            (if (fullText) "<Url type=\"$ACQ\" rel=\"related\" template=\"$base/opds/search?query={searchTerms}&amp;full_text=y${v(vl)}\"/>" else "") +
            "</OpenSearchDescription>"

    private fun x(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
}
