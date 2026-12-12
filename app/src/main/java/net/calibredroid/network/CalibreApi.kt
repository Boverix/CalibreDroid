package net.calibredroid.network

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import net.calibredroid.data.BookMetadata
import net.calibredroid.data.BooksInit
import net.calibredroid.data.CategoryResult
import net.calibredroid.data.CalibreJson
import net.calibredroid.data.LibraryInfo
import net.calibredroid.data.SearchResult
import retrofit2.http.GET
import retrofit2.http.Path
import retrofit2.http.Query

/**
 * The subset of the calibre Content Server JSON API used by this app.
 * See src/calibre/srv/ajax.py in the calibre sources.
 *
 * Paths are relative (no leading slash) so a server running with
 * `--url-prefix /calibre` works when the base URL includes the prefix.
 */
interface CalibreApi {

    @GET("ajax/library-info")
    suspend fun libraryInfo(): LibraryInfo

    @GET("ajax/search/{library_id}")
    suspend fun search(
        @Path("library_id") libraryId: String,
        @Query("query") query: String,
        @Query("num") num: Int,
        @Query("offset") offset: Int,
        @Query("sort") sort: String,
        @Query("sort_order") sortOrder: String,
        @Query("vl") vl: String? = null,
    ): SearchResult

    /** What calibre's web app loads first; used here for the virtual libraries. */
    @GET("interface-data/books-init")
    suspend fun booksInit(
        @Query("library_id") libraryId: String,
        @Query("num") num: Int = 0,
    ): BooksInit

    /**
     * Returns book_id (as a string) -> metadata, or JSON null when a book is missing or not
     * visible to this user. Decode with [decodeBooks]: Retrofit's converter cannot see the
     * nullability of a map's values, so a typed Map<String, BookMetadata?> fails on null.
     */
    @GET("ajax/books/{library_id}")
    suspend fun books(
        @Path("library_id") libraryId: String,
        @Query("ids") ids: String,
        @Query("category_urls") categoryUrls: Boolean = false,
    ): Map<String, JsonElement>

    /**
     * The items of one Tag browser category (authors, series, tags…) with book counts.
     * [encodedName] is the category's key in hex (calibre's encode_name()).
     */
    @GET("ajax/category/{name}/{library_id}")
    suspend fun category(
        @Path("name") encodedName: String,
        @Path("library_id") libraryId: String,
        @Query("num") num: Int,
        @Query("offset") offset: Int = 0,
        @Query("sort") sort: String = "name",
        @Query("sort_order") sortOrder: String = "asc",
        @Query("vl") vl: String? = null,
    ): CategoryResult
}

/** book_id -> metadata, null for books the server reported as missing or hidden. */
fun decodeBooks(raw: Map<String, JsonElement>): Map<String, BookMetadata?> =
    raw.mapValues { (_, v) -> (v as? JsonObject)?.let { CalibreJson.decodeFromJsonElement(BookMetadata.serializer(), it) } }
