package net.calibredroid.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import net.calibredroid.local.CategoryField
import net.calibredroid.local.CategoryItem
import net.calibredroid.local.MetadataEdit
import net.calibredroid.local.epub.PolishOptions
import net.calibredroid.local.epub.PolishReport
import java.io.File

/**
 * Access to one calibre server: the only data API the ViewModels see.
 * [CalibreRepository] is the network implementation; tests use a fake.
 *
 * Unlike NowInAndroid's offline-first repositories this is request/response:
 * calibre's server is the source of truth and does the searching and paging.
 */
interface LibraryRepository {
    /** True for the on-device library: books are local files and can be edited. */
    val isLocal: Boolean get() = false

    /** Emits when the library's contents change (books added, edited, deleted). */
    val changes: Flow<Unit> get() = emptyFlow()

    /** Something Coil can load (URL string or File) for a cover or thumbnail, or null. */
    fun coverModel(libraryId: String, bookId: Int, thumbnail: Boolean): Any?

    suspend fun libraryInfo(): LibraryInfo

    /** One page of search results with their metadata, in server order. */
    suspend fun searchPage(
        libraryId: String,
        query: String,
        sort: SortField,
        ascending: Boolean,
        offset: Int,
        pageSize: Int = PAGE_SIZE,
        /** A virtual library to search in (calibre's `vl`), or null for the whole library. */
        vl: String? = null,
    ): Pair<SearchResult, List<Book>>

    /** calibre's virtual libraries (name -> search) of [libraryId]; empty if the server has none. */
    suspend fun virtualLibraries(libraryId: String): Map<String, String> = emptyMap()

    /** Creates or changes a virtual library; [previousName] renames one. Only the phone library supports this. */
    suspend fun saveVirtualLibrary(libraryId: String, name: String, search: String, previousName: String?): Unit =
        throw UnsupportedOperationException("Virtual libraries of a calibre server are edited in calibre")

    suspend fun deleteVirtualLibrary(libraryId: String, name: String): Unit =
        throw UnsupportedOperationException("Virtual libraries of a calibre server are edited in calibre")

    suspend fun book(libraryId: String, bookId: Int): Book

    /** Authors, series, tags… of the library, with book counts (calibre's Tag browser), sorted by name. */
    suspend fun categoryItems(libraryId: String, field: CategoryField, vl: String? = null): List<CategoryItem>

    /** Where a downloaded format lives on the device (may not exist yet). */
    fun localFile(libraryId: String, book: Book, format: String): File

    fun downloadedFormats(libraryId: String, book: Book): Set<String>

    /** Downloads one format, reporting progress in 0..1 (or -1 when the size is unknown). */
    suspend fun download(libraryId: String, book: Book, format: String, onProgress: (Float) -> Unit): File

    fun deleteDownload(libraryId: String, book: Book, format: String): Boolean

    suspend fun updateMetadata(libraryId: String, bookId: Int, edit: MetadataEdit): Book =
        throw UnsupportedOperationException("This library is read-only")

    suspend fun deleteBook(libraryId: String, bookId: Int): Unit =
        throw UnsupportedOperationException("This library is read-only")

    // ---- Changing the books' EPUB files (the phone library only) ----

    /** Formats of [book] whose files can be polished and edited (EPUB, KEPUB). */
    fun editableFormats(libraryId: String, book: Book): List<String> = emptyList()

    /** Whether a copy from before the first polish or edit of [format] is kept. */
    fun hasOriginal(libraryId: String, bookId: Int, format: String): Boolean = false

    suspend fun setCover(libraryId: String, bookId: Int, image: ByteArray): Book =
        throw UnsupportedOperationException("This library is read-only")

    suspend fun polish(libraryId: String, bookId: Int, format: String, options: PolishOptions): PolishReport =
        throw UnsupportedOperationException("This library is read-only")

    suspend fun restoreOriginal(libraryId: String, bookId: Int, format: String): Book =
        throw UnsupportedOperationException("This library is read-only")

    companion object {
        const val PAGE_SIZE = 50
    }
}
