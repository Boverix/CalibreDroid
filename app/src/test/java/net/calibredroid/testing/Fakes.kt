package net.calibredroid.testing

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import net.calibredroid.data.Book
import net.calibredroid.data.BookMetadata
import net.calibredroid.data.LibraryInfo
import net.calibredroid.data.LibraryRepository
import net.calibredroid.data.SearchResult
import net.calibredroid.data.ServerSettings
import net.calibredroid.data.SettingsRepository
import net.calibredroid.data.SortField
import net.calibredroid.local.CategoryField
import net.calibredroid.local.CategoryItem
import java.io.File
import java.io.IOException

class FakeSettingsRepository(initial: ServerSettings = ServerSettings(url = "http://test/")) : SettingsRepository {
    private val flow = MutableStateFlow(initial)
    override val settings: StateFlow<ServerSettings> = flow
    override fun update(transform: (ServerSettings) -> ServerSettings) { flow.value = transform(flow.value) }
}

fun testBook(id: Int, title: String = "Book $id", formats: List<String> = listOf("epub")) =
    Book(id, BookMetadata(title = title, authors = listOf("Author $id"), formats = formats))

/** In-memory calibre server with test hooks. */
class FakeLibraryRepository(
    var libraries: Map<String, String> = mapOf("Main" to "Main library", "Other" to "Other library"),
    var defaultLibrary: String = "Main",
    var books: Map<String, List<Book>> = mapOf("Main" to (1..120).map { testBook(it) }, "Other" to listOf(testBook(500))),
) : LibraryRepository {

    var failWith: String? = null
    val searchCalls = mutableListOf<Triple<String, String, Int>>()
    val downloaded = mutableSetOf<Pair<Int, String>>()
    /** When set, downloads suspend until completed by the test. */
    var downloadGate: CompletableDeferred<Unit>? = null
    var downloadsStarted = 0
    var downloadsCancelled = 0

    override fun coverModel(libraryId: String, bookId: Int, thumbnail: Boolean): Any? = null

    private fun maybeFail() { failWith?.let { throw IOException(it) } }

    override suspend fun libraryInfo(): LibraryInfo {
        maybeFail()
        return LibraryInfo(libraries, defaultLibrary)
    }

    override suspend fun searchPage(
        libraryId: String, query: String, sort: SortField, ascending: Boolean, offset: Int, pageSize: Int, vl: String?,
    ): Pair<SearchResult, List<Book>> {
        maybeFail()
        searchCalls += Triple(libraryId, query, offset)
        lastVl = vl
        // A virtual library here is a title substring, like the query.
        val vlSearch = vl?.let { virtualLibraries.getValue(it) }
        val all = books[libraryId].orEmpty()
            .filter { vlSearch == null || vlSearch in it.title }
            .filter { query.isBlank() || query in it.title }
        val page = all.drop(offset).take(pageSize)
        return SearchResult(totalNum = all.size, offset = offset, num = page.size, bookIds = page.map { it.id }) to page
    }

    var virtualLibraries: Map<String, String> = emptyMap()
    var lastVl: String? = null

    override suspend fun virtualLibraries(libraryId: String): Map<String, String> = virtualLibraries

    override suspend fun categoryItems(libraryId: String, field: CategoryField, vl: String?): List<CategoryItem> {
        maybeFail()
        val values = books[libraryId].orEmpty().flatMap { if (field == CategoryField.AUTHORS) it.meta.authors else emptyList() }
        return values.groupingBy { it }.eachCount().map { (name, n) -> CategoryItem(name, n, 0.0) }.sortedBy { it.name }
    }

    override suspend fun book(libraryId: String, bookId: Int): Book {
        maybeFail()
        return books[libraryId].orEmpty().first { it.id == bookId }
    }

    override fun localFile(libraryId: String, book: Book, format: String) = File("/fake/${book.id}.$format")

    override fun downloadedFormats(libraryId: String, book: Book) =
        downloaded.filter { it.first == book.id }.map { it.second }.toSet()

    override suspend fun download(libraryId: String, book: Book, format: String, onProgress: (Float) -> Unit): File {
        downloadsStarted++
        onProgress(0.5f)
        try {
            downloadGate?.await()
        } catch (e: CancellationException) {
            downloadsCancelled++
            throw e
        }
        maybeFail()
        downloaded += book.id to format
        return localFile(libraryId, book, format)
    }

    override fun deleteDownload(libraryId: String, book: Book, format: String) = downloaded.remove(book.id to format)
}
