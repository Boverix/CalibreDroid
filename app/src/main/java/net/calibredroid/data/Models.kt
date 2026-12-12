package net.calibredroid.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Response of `GET /ajax/library-info`. */
@Serializable
data class LibraryInfo(
    /** library_id -> human readable library name */
    @SerialName("library_map") val libraryMap: Map<String, String> = emptyMap(),
    @SerialName("default_library") val defaultLibrary: String? = null,
)

/** Response of `GET /ajax/search/{library_id}`. Only ids are returned; metadata comes from /ajax/books. */
@Serializable
data class SearchResult(
    @SerialName("total_num") val totalNum: Int = 0,
    val offset: Int = 0,
    val num: Int = 0,
    @SerialName("num_books_without_search") val numBooksWithoutSearch: Int = 0,
    @SerialName("book_ids") val bookIds: List<Int> = emptyList(),
    @SerialName("library_id") val libraryId: String? = null,
    @SerialName("bad_restriction") val badRestriction: String? = null,
)

/** Part of `GET /interface-data/books-init`: the virtual libraries (name -> search). */
@Serializable
data class BooksInit(
    @SerialName("virtual_libraries") val virtualLibraries: Map<String, String> = emptyMap(),
)

/** Response of `GET /ajax/category/{hex name}/{library_id}`: one Tag browser category. */
@Serializable
data class CategoryResult(
    @SerialName("total_num") val totalNum: Int = 0,
    val offset: Int = 0,
    val num: Int = 0,
    val items: List<CategoryEntry> = emptyList(),
)

@Serializable
data class CategoryEntry(
    val name: String,
    val count: Int = 0,
    @SerialName("average_rating") val averageRating: Double = 0.0,
)

/**
 * One entry of `GET /ajax/books/{library_id}?ids=...`, produced by calibre's
 * `book_to_json()`. Only the fields this app uses are declared.
 */
@Serializable
data class BookMetadata(
    val title: String? = null,
    val authors: List<String> = emptyList(),
    val series: String? = null,
    @SerialName("series_index") val seriesIndex: Double? = null,
    val tags: List<String> = emptyList(),
    /** HTML description */
    val comments: String? = null,
    val publisher: String? = null,
    val pubdate: String? = null,
    val timestamp: String? = null,
    val languages: List<String> = emptyList(),
    /** 0..5, already halved by the server */
    val rating: Double? = null,
    val uuid: String? = null,
    /** Lower-case format names, e.g. ["azw3", "epub"] */
    val formats: List<String> = emptyList(),
    @SerialName("format_metadata") val formatMetadata: Map<String, FormatMetadata> = emptyMap(),
    /** Single entry map: preferred format -> download path */
    @SerialName("main_format") val mainFormat: Map<String, String>? = null,
)

@Serializable
data class FormatMetadata(
    val size: Long? = null,
    val mtime: String? = null,
)

/** A book as shown in the UI. */
data class Book(val id: Int, val meta: BookMetadata) {
    val title: String get() = meta.title?.takeIf { it.isNotBlank() } ?: "Unknown"
    val authorsText: String get() = meta.authors.joinToString(" & ").ifEmpty { "Unknown" }
    val seriesText: String?
        get() = meta.series?.takeIf { it.isNotBlank() }?.let { s ->
            val idx = meta.seriesIndex
            if (idx == null) s
            else if (idx % 1.0 == 0.0) "$s [${idx.toLong()}]"
            else "$s [$idx]"
        }
    val preferredFormat: String? get() = meta.mainFormat?.keys?.firstOrNull() ?: meta.formats.firstOrNull()
}

enum class SortField(val key: String, val label: String, val defaultOrder: String) {
    DATE_ADDED("timestamp", "Date added", "desc"),
    TITLE("title", "Title", "asc"),
    AUTHOR("authors", "Author", "asc"),
    PUBLISHED("pubdate", "Published", "desc"),
    RATING("rating", "Rating", "desc"),
    MODIFIED("last_modified", "Modified", "desc"),
}
