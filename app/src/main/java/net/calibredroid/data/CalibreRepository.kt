package net.calibredroid.data

import android.content.Context
import coil.ImageLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.calibredroid.local.CategoryField
import net.calibredroid.local.CategoryItem
import net.calibredroid.network.CalibreApi
import net.calibredroid.network.CalibreAuth
import net.calibredroid.network.CalibreUrls
import net.calibredroid.network.CertificatePins
import net.calibredroid.network.FileDownloader
import net.calibredroid.network.decodeBooks
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Everything needed to talk to one configured server. Rebuilt when the settings change. */
class CalibreRepository(
    private val context: Context,
    val baseUrl: HttpUrl,
    username: String,
    password: String,
    /** Fingerprint of a trusted self-signed certificate, or "". */
    certificatePin: String = "",
) : LibraryRepository {
    private val auth = CalibreAuth(username, password)

    val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .addInterceptor(auth)
        .authenticator(auth)
        .let { CertificatePins.apply(it, certificatePin) }
        .build()

    private val api: CalibreApi = Retrofit.Builder()
        .baseUrl(baseUrl)
        .client(httpClient)
        .addConverterFactory(CalibreJson.asConverterFactory("application/json".toMediaType()))
        .build()
        .create(CalibreApi::class.java)

    val urls = CalibreUrls(baseUrl)

    /** Coil loader sharing the authenticated HTTP client, for covers. */
    val imageLoader: ImageLoader = ImageLoader.Builder(context)
        .okHttpClient(httpClient)
        .crossfade(true)
        .build()

    override fun coverModel(libraryId: String, bookId: Int, thumbnail: Boolean): Any =
        if (thumbnail) urls.thumbnail(libraryId, bookId) else urls.cover(libraryId, bookId)

    override suspend fun libraryInfo(): LibraryInfo = call { api.libraryInfo() }

    override suspend fun virtualLibraries(libraryId: String): Map<String, String> = try {
        call { api.booksInit(libraryId).virtualLibraries }
    } catch (e: IOException) {
        emptyMap() // Older servers, or servers that are not calibre: no virtual libraries.
    }

    override suspend fun categoryItems(libraryId: String, field: CategoryField, vl: String?): List<CategoryItem> = call {
        val hex = field.key.toByteArray(Charsets.UTF_8).joinToString("") { "%02x".format(it) }
        val items = ArrayList<CategoryItem>()
        // Paged, as calibre caps "num"; stop at 20,000 items.
        while (items.size < 20_000) {
            val page = api.category(hex, libraryId, num = 1000, offset = items.size, vl = vl)
            page.items.mapTo(items) { CategoryItem(it.name, it.count, it.averageRating) }
            if (page.items.isEmpty() || items.size >= page.totalNum) break
        }
        items
    }

    override suspend fun searchPage(
        libraryId: String,
        query: String,
        sort: SortField,
        ascending: Boolean,
        offset: Int,
        pageSize: Int,
        vl: String?,
    ): Pair<SearchResult, List<Book>> = call {
        val result = api.search(
            libraryId, query, pageSize, offset, sort.key, if (ascending) "asc" else "desc", vl,
        )
        val books = if (result.bookIds.isEmpty()) emptyList() else {
            val meta = decodeBooks(api.books(libraryId, result.bookIds.joinToString(",")))
            result.bookIds.mapNotNull { id -> meta[id.toString()]?.let { Book(id, it) } }
        }
        result to books
    }

    override suspend fun book(libraryId: String, bookId: Int): Book = call {
        val meta = decodeBooks(api.books(libraryId, bookId.toString()))[bookId.toString()]
            ?: throw IOException("Book $bookId not found")
        Book(bookId, meta)
    }

    // ---- Downloads -------------------------------------------------------

    override fun localFile(libraryId: String, book: Book, format: String): File {
        val dir = File(context.filesDir, "books/${safe(libraryId)}/${book.id}")
        val name = safe("${book.title} - ${book.authorsText}").take(120)
        return File(dir, "$name.${format.lowercase()}")
    }

    override fun downloadedFormats(libraryId: String, book: Book): Set<String> =
        book.meta.formats.filter { localFile(libraryId, book, it).isFile }.toSet()

    override suspend fun download(
        libraryId: String,
        book: Book,
        format: String,
        onProgress: (Float) -> Unit,
    ): File = FileDownloader.download(
        client = httpClient,
        url = urls.format(libraryId, book.id, format),
        target = localFile(libraryId, book, format),
        errorMessage = ::httpErrorMessage,
        onProgress = onProgress,
    )

    override fun deleteDownload(libraryId: String, book: Book, format: String): Boolean =
        localFile(libraryId, book, format).delete()

    private suspend fun <T> call(block: suspend () -> T): T = withContext(Dispatchers.IO) {
        try {
            block()
        } catch (e: HttpException) {
            throw IOException(httpErrorMessage(e.code()), e)
        }
    }

    companion object {
        private fun safe(s: String) = s.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim()

        fun httpErrorMessage(code: Int) = when (code) {
            401 -> "Wrong username or password"
            403 -> "Access denied by the server (too many failed logins, or this user may not read this library)"
            404 -> "Not found on the server (check the URL and library)"
            else -> "Server error (HTTP $code)"
        }
    }
}
