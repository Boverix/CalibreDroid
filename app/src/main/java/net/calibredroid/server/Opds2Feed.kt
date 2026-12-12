package net.calibredroid.server

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import net.calibredroid.local.BookFormats
import net.calibredroid.local.CategoryField
import net.calibredroid.local.LocalBookRecord
import net.calibredroid.local.LocalLibrary
import net.calibredroid.local.SearchSyntaxException
import java.net.URLEncoder

/**
 * An OPDS 2.0 catalog (JSON), with the same structure as the OPDS 1 catalog, and
 * Divina manifests so that comic readers can stream CBZ comics page by page.
 */
internal object Opds2Feed {
    const val TYPE = "application/opds+json"
    const val DIVINA = "application/divina+json"
    private const val PAGE_SIZE = 50
    private const val CATEGORY_PAGE_SIZE = 100
    private val BROWSE = listOf(CategoryField.AUTHORS, CategoryField.SERIES, CategoryField.TAGS, CategoryField.PUBLISHER, CategoryField.LANGUAGES)

    private fun v(vl: String?, first: Boolean = false) =
        if (vl.isNullOrEmpty()) "" else (if (first) "?" else "&") + "vl=" + enc(vl)

    private fun links(base: String, self: String, vl: String?, up: Boolean = true, paging: List<JsonObject> = emptyList()) = buildJsonArray {
        addJsonObject { put("rel", "self"); put("href", self); put("type", TYPE) }
        addJsonObject { put("rel", "start"); put("href", "$base/opds2${v(vl, true)}"); put("type", TYPE) }
        if (up) addJsonObject { put("rel", "up"); put("href", "$base/opds2${v(vl, true)}"); put("type", TYPE) }
        addJsonObject {
            put("rel", "search"); put("href", "$base/opds2/books{?query}" + if (vl.isNullOrEmpty()) "" else "&vl=${enc(vl)}")
            put("type", TYPE); put("templated", true)
        }
        paging.forEach { add(it) }
    }

    private fun nav(title: String, href: String, count: Int? = null) = buildJsonObject {
        put("title", title); put("href", href); put("type", TYPE); put("rel", "subsection")
        if (count != null) putJsonObject("properties") { put("numberOfItems", count) }
    }

    fun root(library: LocalLibrary, base: String, vl: String? = null): JsonObject = buildJsonObject {
        putJsonObject("metadata") { put("title", vl ?: library.libraryName) }
        put("links", links(base, "$base/opds2${v(vl, true)}", vl, up = false))
        val n = library.count(vl)
        putJsonArray("navigation") {
            add(nav("Newest", "$base/opds2/books?sort=timestamp${v(vl)}", n))
            add(nav("Title", "$base/opds2/books?sort=title${v(vl)}", n))
            for (f in BROWSE) {
                val count = library.categories(f, vl = vl).size
                if (count > 0) add(nav("By ${f.label.lowercase()}", "$base/opds2/category/${f.key}${v(vl, true)}", count))
            }
            if (vl == null) for (name in library.virtualLibraries().keys) {
                add(nav("Virtual library: $name", "$base/opds2?vl=${enc(name)}", library.count(name)))
            }
        }
    }

    fun category(library: LocalLibrary, base: String, field: CategoryField, offset: Int, vl: String? = null): JsonObject {
        val items = library.categories(field, vl = vl)
        val start = offset.coerceIn(0, maxOf(0, items.size))
        val self = "$base/opds2/category/${field.key}?offset=$start${v(vl)}"
        return buildJsonObject {
            putJsonObject("metadata") {
                put("title", field.label); put("numberOfItems", items.size); put("itemsPerPage", CATEGORY_PAGE_SIZE)
            }
            put("links", links(base, self, vl, paging = pageLinks("$base/opds2/category/${field.key}?offset=", start, CATEGORY_PAGE_SIZE, items.size, vl)))
            putJsonArray("navigation") {
                val sort = if (field == CategoryField.SERIES) "series" else "title"
                for (item in items.drop(start).take(CATEGORY_PAGE_SIZE)) {
                    add(nav(item.name, "$base/opds2/books?query=${enc(field.query(item.name))}&sort=$sort${v(vl)}", item.count))
                }
            }
        }
    }

    private fun pageLinks(prefix: String, start: Int, size: Int, total: Int, vl: String?): List<JsonObject> = buildList {
        if (start > 0) add(buildJsonObject { put("rel", "previous"); put("href", "$prefix${maxOf(0, start - size)}${v(vl)}"); put("type", TYPE) })
        if (start + size < total) add(buildJsonObject { put("rel", "next"); put("href", "$prefix${start + size}${v(vl)}"); put("type", TYPE) })
    }

    fun catalog(library: LocalLibrary, base: String, query: String, sort: String, offset: Int, vl: String? = null, fullTextIds: List<Int>? = null): JsonObject {
        val sortKey = sort.takeIf { it in setOf("timestamp", "title", "authors", "series", "rating", "pubdate") } ?: "timestamp"
        val ascending = sortKey in setOf("title", "authors", "series")
        val ids = fullTextIds ?: try {
            library.search(query, sortKey, ascending, vl)
        } catch (e: SearchSyntaxException) {
            emptyList()
        }
        val start = offset.coerceIn(0, maxOf(0, ids.size))
        val prefix = "$base/opds2/books?query=${enc(query)}&sort=$sortKey" + (if (fullTextIds != null) "&full_text=y" else "") + "&offset="
        val title = when {
            fullTextIds != null -> "Text: $query"
            query.isNotEmpty() -> query.substringAfter("\"=").removeSuffix("\"").ifEmpty { query }
            sortKey == "title" -> "By title"
            else -> "Newest"
        }
        return buildJsonObject {
            putJsonObject("metadata") {
                put("title", title); put("numberOfItems", ids.size); put("itemsPerPage", PAGE_SIZE)
                put("currentPage", start / PAGE_SIZE + 1)
            }
            put("links", links(base, "$prefix$start${v(vl)}", vl, paging = pageLinks(prefix, start, PAGE_SIZE, ids.size, vl)))
            putJsonArray("publications") {
                for (id in ids.drop(start).take(PAGE_SIZE)) library.get(id)?.let { add(publication(it, base, library.libraryId)) }
            }
        }
    }

    private fun isComic(r: LocalBookRecord) = "cbz" in r.formats && r.formats.keys.none { it in setOf("epub", "azw3", "mobi", "pdf") }

    fun publication(r: LocalBookRecord, base: String, libraryId: String): JsonObject = buildJsonObject {
        val lib = enc(libraryId)
        putJsonObject("metadata") {
            put("@type", if (isComic(r)) "http://schema.org/ComicIssue" else "http://schema.org/Book")
            put("title", r.title)
            put("identifier", "urn:uuid:${r.uuid}")
            put("modified", r.lastModified)
            r.pubdate?.let { put("published", it.take(10)) }
            if (r.authors.isNotEmpty()) putJsonArray("author") { r.authors.forEach { a -> addJsonObject { put("name", a) } } }
            r.publisher?.let { p -> putJsonArray("publisher") { addJsonObject { put("name", p) } } }
            if (r.languages.isNotEmpty()) putJsonArray("language") { r.languages.forEach { add(JsonPrimitive(it)) } }
            if (r.tags.isNotEmpty()) putJsonArray("subject") { r.tags.forEach { t -> addJsonObject { put("name", t) } } }
            r.comments?.let { put("description", it) }
            r.series?.let { s ->
                putJsonObject("belongsTo") {
                    putJsonArray("series") { addJsonObject { put("name", s); r.seriesIndex?.let { put("position", it) } } }
                }
            }
        }
        putJsonArray("links") {
            for ((fmt, f) in r.formats.toSortedMap()) addJsonObject {
                put("rel", "http://opds-spec.org/acquisition")
                put("href", "$base/get/$fmt/${r.id}/$lib")
                put("type", BookFormats.mimeType(fmt))
                put("title", fmt.uppercase())
                putJsonObject("properties") { put("length", f.size) }
            }
            if ("cbz" in r.formats) addJsonObject {
                put("rel", "http://opds-spec.org/acquisition/open-access")
                put("href", "$base/opds2/divina/${r.id}")
                put("type", DIVINA)
                put("title", "Read page by page")
            }
        }
        if (r.hasCover) putJsonArray("images") {
            addJsonObject { put("href", "$base/get/cover/${r.id}/$lib"); put("type", "image/jpeg") }
            addJsonObject { put("href", "$base/get/thumb/${r.id}/$lib?sz=180x270"); put("type", "image/jpeg"); put("width", 180); put("height", 270) }
        }
    }

    /** A Divina (Readium Web Publication) manifest that streams a CBZ comic's pages. */
    fun divina(r: LocalBookRecord, comic: ComicBook, base: String, libraryId: String): JsonObject = buildJsonObject {
        put("@context", "https://readium.org/webpub-manifest/context.jsonld")
        putJsonObject("metadata") {
            put("@type", "http://schema.org/ComicIssue")
            put("conformsTo", "https://readium.org/webpub-manifest/profiles/divina")
            put("title", r.title)
            put("identifier", "urn:uuid:${r.uuid}")
            put("modified", r.lastModified)
            if (r.authors.isNotEmpty()) putJsonArray("author") { r.authors.forEach { a -> addJsonObject { put("name", a) } } }
            if (r.languages.isNotEmpty()) putJsonArray("language") { r.languages.forEach { add(JsonPrimitive(it)) } }
            put("readingProgression", if (comic.rightToLeft) "rtl" else "ltr")
            put("numberOfPages", comic.pages.size)
            putJsonObject("presentation") { put("layout", "fixed"); put("fit", "contain") }
        }
        putJsonArray("links") {
            addJsonObject { put("rel", "self"); put("href", "$base/opds2/divina/${r.id}"); put("type", DIVINA) }
            addJsonObject { put("rel", "alternate"); put("href", "$base/get/cbz/${r.id}/${enc(libraryId)}"); put("type", BookFormats.mimeType("cbz")) }
        }
        putJsonArray("readingOrder") {
            comic.pages.forEachIndexed { i, page ->
                addJsonObject { put("href", "$base/comic/${r.id}/${i + 1}"); put("type", ComicBook.mimeType(page)) }
            }
        }
        if (r.hasCover) putJsonArray("resources") {
            addJsonObject { put("rel", "cover"); put("href", "$base/get/cover/${r.id}/${enc(libraryId)}"); put("type", "image/jpeg") }
        }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
}
