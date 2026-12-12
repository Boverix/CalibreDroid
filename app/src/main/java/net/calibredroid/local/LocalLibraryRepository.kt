package net.calibredroid.local

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import net.calibredroid.data.Book
import net.calibredroid.data.BookMetadata
import net.calibredroid.data.FormatMetadata
import net.calibredroid.data.LibraryInfo
import net.calibredroid.data.LibraryRepository
import net.calibredroid.data.SearchResult
import net.calibredroid.data.SortField
import net.calibredroid.local.epub.EpubPolisher
import net.calibredroid.local.epub.PolishOptions
import net.calibredroid.local.epub.PolishReport
import java.io.File
import java.io.IOException

/** The on-device library behind the same interface the screens use for a remote calibre server. */
class LocalLibraryRepository(
    private val library: LocalLibrary,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : LibraryRepository {

    override val isLocal = true
    override val changes: Flow<Unit> get() = library.changes

    override fun coverModel(libraryId: String, bookId: Int, thumbnail: Boolean): Any? =
        library.coverFile(bookId)

    override suspend fun libraryInfo() =
        LibraryInfo(mapOf(library.libraryId to library.libraryName), library.libraryId)

    override suspend fun searchPage(
        libraryId: String, query: String, sort: SortField, ascending: Boolean, offset: Int, pageSize: Int, vl: String?,
    ): Pair<SearchResult, List<Book>> = withContext(io) {
        checkLibrary(libraryId)
        val ids = try {
            library.search(query, sort.key, ascending, vl)
        } catch (e: SearchSyntaxException) {
            throw IOException("Invalid search: ${e.message}", e)
        }
        val page = ids.drop(offset).take(pageSize)
        val result = SearchResult(
            totalNum = ids.size, offset = offset, num = page.size,
            numBooksWithoutSearch = library.count(vl), bookIds = page, libraryId = libraryId,
        )
        result to page.mapNotNull { id -> library.get(id)?.let { Book(id, toMetadata(it)) } }
    }

    override suspend fun categoryItems(libraryId: String, field: CategoryField, vl: String?): List<CategoryItem> = withContext(io) {
        checkLibrary(libraryId)
        try {
            library.categories(field, vl = vl)
        } catch (e: SearchSyntaxException) {
            throw IOException(e.message, e)
        }
    }

    override suspend fun virtualLibraries(libraryId: String): Map<String, String> = withContext(io) {
        checkLibrary(libraryId)
        library.virtualLibraries()
    }

    override suspend fun saveVirtualLibrary(libraryId: String, name: String, search: String, previousName: String?) = withContext(io) {
        checkLibrary(libraryId)
        try {
            library.setVirtualLibrary(name, search, previousName)
        } catch (e: SearchSyntaxException) {
            throw IOException(e.message, e)
        }
    }

    override suspend fun deleteVirtualLibrary(libraryId: String, name: String) = withContext(io) {
        checkLibrary(libraryId)
        library.deleteVirtualLibrary(name)
    }

    override suspend fun book(libraryId: String, bookId: Int): Book = withContext(io) {
        checkLibrary(libraryId)
        library.get(bookId)?.let { Book(bookId, toMetadata(it)) } ?: throw IOException("Book $bookId not found")
    }

    override fun localFile(libraryId: String, book: Book, format: String): File =
        library.formatFile(book.id, format) ?: File(library.bookDir(book.id), "missing.$format")

    /** Every format of a local book is on the device. */
    override fun downloadedFormats(libraryId: String, book: Book): Set<String> =
        book.meta.formats.filter { library.formatFile(book.id, it) != null }.toSet()

    override suspend fun download(libraryId: String, book: Book, format: String, onProgress: (Float) -> Unit): File =
        library.formatFile(book.id, format) ?: throw IOException("The ${format.uppercase()} file is missing")

    /** Removing a local book's files is "delete book", handled by [deleteBook]. */
    override fun deleteDownload(libraryId: String, book: Book, format: String) = false

    override suspend fun updateMetadata(libraryId: String, bookId: Int, edit: MetadataEdit): Book = withContext(io) {
        checkLibrary(libraryId)
        Book(bookId, toMetadata(library.update(bookId, edit)))
    }

    override suspend fun deleteBook(libraryId: String, bookId: Int) = withContext(io) {
        checkLibrary(libraryId)
        library.delete(bookId)
    }

    override fun editableFormats(libraryId: String, book: Book): List<String> = library.editableFormats(book.id)

    override fun hasOriginal(libraryId: String, bookId: Int, format: String) = library.originalFile(bookId, format) != null

    override suspend fun setCover(libraryId: String, bookId: Int, image: ByteArray): Book = withContext(io) {
        checkLibrary(libraryId)
        Book(bookId, toMetadata(library.setCover(bookId, image)))
    }

    override suspend fun polish(libraryId: String, bookId: Int, format: String, options: PolishOptions): PolishReport = withContext(io) {
        checkLibrary(libraryId)
        val title = library.get(bookId)?.title
        library.editEpub(bookId, format, keepOriginal = true) { EpubPolisher.polish(it, options, title) }
    }

    override suspend fun restoreOriginal(libraryId: String, bookId: Int, format: String): Book = withContext(io) {
        checkLibrary(libraryId)
        library.restoreOriginal(bookId, format)
        Book(bookId, toMetadata(library.get(bookId) ?: throw IOException("Book $bookId not found")))
    }

    private fun checkLibrary(id: String) {
        if (id != library.libraryId) throw IOException("Library $id not found")
    }

    companion object {
        /** The JSON shape calibre's server produces, shared by the app and the built-in content server. */
        fun toMetadata(r: LocalBookRecord) = BookMetadata(
            title = r.title,
            authors = r.authors,
            series = r.series,
            seriesIndex = r.seriesIndex,
            tags = r.tags,
            comments = r.comments,
            publisher = r.publisher,
            pubdate = r.pubdate,
            timestamp = r.timestamp,
            languages = r.languages,
            rating = r.rating,
            uuid = r.uuid,
            formats = r.formats.keys.sorted(),
            formatMetadata = r.formats.mapValues { (_, f) -> FormatMetadata(size = f.size, mtime = f.mtime) },
            mainFormat = preferredFormat(r.formats.keys)?.let { mapOf(it to "") },
        )

        private val PREFERENCE = listOf("epub", "kepub", "azw3", "mobi", "pdf", "fb2")

        fun preferredFormat(formats: Collection<String>): String? =
            PREFERENCE.firstOrNull { it in formats } ?: formats.minOrNull()
    }
}
